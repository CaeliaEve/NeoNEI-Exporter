package com.neonei.exporter.capture;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.gtnewhorizon.structurelib.StructureLibAPI;
import com.gtnewhorizon.structurelib.alignment.constructable.IConstructable;
import com.gtnewhorizon.structurelib.alignment.constructable.IMultiblockInfoContainer;
import com.gtnewhorizon.structurelib.alignment.enumerable.ExtendedFacing;
import com.gtnewhorizon.structurelib.structure.IChannelDefinition;
import com.mojang.authlib.GameProfile;
import cpw.mods.fml.common.Loader;
import gregtech.api.GregTechAPI;
import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.threads.RunnableMachineUpdate;
import net.minecraft.block.Block;
import net.minecraft.client.multiplayer.ChunkProviderClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.profiler.Profiler;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ChunkCoordinates;
import net.minecraft.util.IChatComponent;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import net.minecraft.world.WorldProviderSurface;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.storage.SaveHandlerMP;
import net.minecraftforge.common.util.ForgeDirection;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

import static com.neonei.exporter.capture.CaptureRows.object;

final class StructureDomainCollector {
    private static final String DOMAIN = "structures";
    private static final int MAX_VOXELS = 16384;
    private static final int MAX_TIERS = 64;
    private static final long VARIANT_TIME = TimeUnit.SECONDS.toNanos(10);
    private static final Position CONTROLLER_POS = new Position(0, 64, 0);
    private static final Comparator<Position> VOXEL_ORDER =
            Comparator.comparingInt(Position::y).thenComparingInt(Position::z).thenComparingInt(Position::x);
    private static final Comparator<PaletteKey> PALETTE_ORDER =
            Comparator.comparing(PaletteKey::item).thenComparing(PaletteKey::modelJson);

    record Position(int x, int y, int z) {}
    private record PaletteKey(String item, String modelJson) {}
    private record VisualState(Block block, int meta, int mteId, ForgeDirection frontFacing) {}
    private record Voxel(int x, int y, int z, PaletteKey key) {}
    record BlockSnapshot(JsonObject summary, List<Voxel> voxels, Map<PaletteKey, JsonArray> models) {
        boolean hasVoxels() { return !summary.get("voxelsTruncated").getAsBoolean(); }

        boolean sameLayout(BlockSnapshot other, Runnable checkTime) {
            if (voxels.size() != other.voxels.size()
                    || !summary.get("dimensions").equals(other.summary.get("dimensions"))
                    || !Objects.equals(summary.get("controllerPos"), other.summary.get("controllerPos"))) return false;
            for (int i = 0; i < voxels.size(); i++) {
                checkTime.run();
                if (!voxels.get(i).equals(other.voxels.get(i))) return false;
            }
            return true;
        }
    }

    record ChannelBounds(int min, int max) {}
    private record TierInfo(int maxTier, Map<String, ChannelBounds> channels) {
        static final TierInfo NONE = new TierInfo(1, Map.of());
    }
    private record RendererHint(IConstructable prototype, ItemStack stack) {}
    private record Preview(BlockSnapshot blocks, TierInfo tiers, ItemStack controller) {}

    @FunctionalInterface
    interface ModelAt {
        JsonArray capture(Position p) throws Exception;
    }

    @FunctionalInterface
    private interface PreviewSetup {
        IConstructable place(PreviewWorld world) throws Exception;
    }

    @FunctionalInterface
    private interface WorldAction<T> {
        T run(PreviewWorld world) throws Exception;
    }

    @FunctionalInterface
    private interface GregTechEntry {
        void collect(CaptureRows rows, BlockModelCapturer capturer, RendererTiers tiers) throws Exception;
    }

    void collect(CaptureSession session, boolean localeOnly) throws Exception {
        if (!Loader.isModLoaded("structurelib")) return;
        boolean gregtech = Loader.isModLoaded("gregtech");
        boolean renderer = Loader.isModLoaded("blockrenderer6343");
        List<GregTechEntry> machines = gregtech ? gregTechEntries(session, localeOnly) : List.of();
        var containers = session.game(rows -> new TreeMap<>(IMultiblockInfoContainer.MULTIBLOCK_MAP)
                .entrySet().stream().toList());
        RendererTiers rendererTiers = renderer && !localeOnly ? session.game(rows -> RendererTiers.load()) : null;
        Map<String, RendererHint> hints = renderer && !containers.isEmpty()
                ? session.game(rows -> rendererHints()) : Map.of();
        try (BlockModelCapturer capturer = localeOnly ? null : new BlockModelCapturer()) {
            session.batches(DOMAIN, machines.size() + containers.size(), localeOnly ? 512 : 64, (index, rows) -> {
                if (index < machines.size()) {
                    machines.get(index).collect(rows, capturer, rendererTiers);
                } else {
                    var entry = containers.get(index - machines.size());
                    String tileClass = entry.getKey();
                    rows.attempt(DOMAIN, "sl:" + tileClass, index, "controller", () -> {
                        collectStructureLib(tileClass, entry.getValue(), hints.get(tileClass), index, rows, localeOnly,
                                gregtech, capturer, rendererTiers);
                        return null;
                    }, null);
                }
            });
        }
    }

    private static List<GregTechEntry> gregTechEntries(CaptureSession session, boolean localeOnly) throws Exception {
        IMetaTileEntity[] machines = session.game(rows -> GregTechAPI.METATILEENTITIES.clone());
        List<GregTechEntry> entries = new ArrayList<>();
        for (int id = 0; id < machines.length; id++) {
            IMetaTileEntity machine = machines[id];
            if (!(machine instanceof IConstructable)) continue;
            int mteId = id;
            entries.add((rows, capturer, tiers) -> rows.attempt(DOMAIN, "gregtech", mteId, "controller", () -> {
                collectGregTech(mteId, machine, rows, localeOnly, capturer, tiers);
                return null;
            }, null));
        }
        return entries;
    }

    private static void collectGregTech(int id, IMetaTileEntity machine, CaptureRows rows, boolean localeOnly,
                                        BlockModelCapturer capturer, RendererTiers tierLookup) throws Exception {
        ItemStack controller = machine.getStackForm(1).copy();
        String recordId = Integer.toString(id);
        String name = rows.attempt(DOMAIN, recordId, id, "name", () -> controller.copy().getDisplayName(), recordId);
        ItemStack trigger = new ItemStack(StructureLibAPI.getDefaultHologramItem(), 1);
        IConstructable prototype = (IConstructable) machine;
        String[] description = rows.attempt(DOMAIN, recordId, id, "description",
                () -> prototype.getStructureDescription(trigger.copy()), new String[0]);
        JsonArray tooltip = DomainRows.strings(description);
        if (localeOnly) {
            DomainRows.locale(rows, DOMAIN, recordId, name, tooltip);
            return;
        }
        Set<String> links = new LinkedHashSet<>();
        String key = DomainRows.link(links, controller);
        JsonObject data = capturePreviews(key, id, rows, capturer, links, true, ForgeDirection.SOUTH,
                trigger, tierLookup, prototype, world -> placeGregTech(world, id, machine, controller), false).data();
        data.addProperty("mteId", id);
        data.addProperty("controller", key);
        data.add("description", tooltip);
        DomainRows.emit(rows, DomainRows.record(DOMAIN, recordId, name, name + " " + key + " " + tooltip,
                links, data), tooltip);
    }

    private static void collectStructureLib(String tileClass, IMultiblockInfoContainer<?> container,
                                            RendererHint hint, int index, CaptureRows rows, boolean localeOnly,
                                            boolean gregtech, BlockModelCapturer capturer, RendererTiers tierLookup)
            throws Exception {
        Constructor<? extends TileEntity> factory = quietly(() -> {
            Class<?> type = Class.forName(tileClass);
            if (!TileEntity.class.isAssignableFrom(type) || Modifier.isAbstract(type.getModifiers())
                    || gregtech && IGregTechTileEntity.class.isAssignableFrom(type)) return null;
            return type.asSubclass(TileEntity.class).getDeclaredConstructor();
        });
        TileEntity tile = factory == null ? null : quietly(factory::newInstance);
        if (tile == null) return;
        String recordId = "sl:" + tileClass;
        String fallback = tile.getClass().getSimpleName();
        ItemStack knownStack = hint == null ? null : hint.stack();
        if (knownStack == null && tile.blockType != null) {
            knownStack = quietly(() -> new ItemStack(tile.blockType, 1, Math.max(0, tile.blockMetadata)));
        }
        ItemStack trigger = new ItemStack(StructureLibAPI.getDefaultHologramItem(), 1);
        JsonArray tooltip = DomainRows.strings(rows.attempt(DOMAIN, recordId, index, "description",
                () -> container.getDescription(trigger.copy()), new String[0]));
        if (localeOnly) {
            DomainRows.locale(rows, DOMAIN, recordId, localizedName(knownStack, fallback), tooltip);
            return;
        }

        Set<String> links = new LinkedHashSet<>();
        ItemStack placementHint = knownStack;
        PreviewSetup setup = new PreviewSetup() {
            private TileEntity first = tile;

            @Override public IConstructable place(PreviewWorld world) throws Exception {
                TileEntity placed = first == null ? factory.newInstance() : first;
                first = null;
                world.placeController(placed, placementHint);
                return constructable(container, placed);
            }
        };
        var result = capturePreviews(recordId, index, rows, capturer, links, gregtech, ForgeDirection.NORTH,
                trigger, tierLookup, hint == null ? null : hint.prototype(), setup, true);
        ItemStack controller = result.controller() == null ? knownStack : result.controller();
        String name = localizedName(controller, fallback);
        String key = DomainRows.link(links, validStack(controller));
        JsonObject data = result.data();
        data.addProperty("source", "structurelib");
        data.addProperty("tileClass", tileClass);
        data.add("controller", key == null ? JsonNull.INSTANCE : new JsonPrimitive(key));
        data.add("description", tooltip);
        DomainRows.emit(rows, DomainRows.record(DOMAIN, recordId, name,
                name + (key == null ? "" : " " + key) + " " + tooltip, links, data), tooltip);
    }

    @SuppressWarnings("unchecked") // StructureLib registers the tile type and its container together.
    private static IConstructable constructable(IMultiblockInfoContainer<?> container, TileEntity tile) {
        return ((IMultiblockInfoContainer<TileEntity>) container).toConstructable(tile, ExtendedFacing.DEFAULT);
    }

    private static String localizedName(ItemStack stack, String fallback) throws Exception {
        String name = validStack(stack) == null ? null : quietly(() -> stack.copy().getDisplayName());
        return name == null || name.isEmpty() ? fallback : name;
    }

    private static ItemStack validStack(ItemStack stack) {
        return stack == null || stack.getItem() == null ? null : stack;
    }

    private static <T> T quietly(Callable<T> action) throws Exception {
        return CaptureRows.isolate(action, failure -> {}, null);
    }

    private static Map<String, RendererHint> rendererHints() throws Exception {
        Map<String, RendererHint> hints = quietly(() -> {
            var stacksField = Class.forName("blockrenderer6343.integration.structurelib.StructureCompatNEIHandler")
                    .getDeclaredField("stacks");
            stacksField.setAccessible(true);
            // BR publishes this map after its scan; never wait for it or run a scan ourselves.
            if (!(stacksField.get(null) instanceof Map<?, ?> stacks) || stacks.isEmpty()) return Map.of();
            // StructureLib's default wrapper has identity equality. Match its scanned tile type
            // rather than looking up a new wrapper (or reusing the scanner's tile for placement).
            var wrapper = Class.forName(IMultiblockInfoContainer.class.getName() + "$1");
            var tileField = wrapper.getDeclaredField("val$tileEntity");
            tileField.setAccessible(true);
            Map<String, RendererHint> result = new HashMap<>();
            for (var entry : stacks.entrySet()) {
                if (wrapper.isInstance(entry.getKey()) && tileField.get(entry.getKey()) instanceof TileEntity tile) {
                    ItemStack stack = entry.getValue() instanceof ItemStack item ? validStack(item) : null;
                    result.put(tile.getClass().getName(),
                            new RendererHint((IConstructable) entry.getKey(), stack == null ? null : stack.copy()));
                }
            }
            return result;
        });
        return hints == null ? Map.of() : hints;
    }

    private record RendererTiers(Method getTierData, Method maxTier, Method channelMaxima, Method definitions) {
        static RendererTiers load() throws Exception {
            return quietly(() -> {
                Class<?> type = Class.forName("blockrenderer6343.client.utils.ConstructableData");
                return new RendererTiers(type.getMethod("getTierData", IConstructable.class),
                        type.getMethod("getMaxTotalTier"), type.getMethod("getChannelMaxTierMap"),
                        type.getMethod("getChannelDefinitions"));
            });
        }

        TierInfo read(IConstructable constructable) throws Exception {
            if (constructable == null) return TierInfo.NONE;
            TierInfo info = quietly(() -> {
                Object data = getTierData.invoke(null, constructable);
                if (data == null) return TierInfo.NONE;
                Map<String, ChannelBounds> channels = new HashMap<>();
                if (channelMaxima.invoke(data) instanceof Map<?, ?> maxima) {
                    maxima.forEach((name, max) -> {
                        if (name instanceof String channel && max instanceof Number value)
                            channels.put(channel, new ChannelBounds(1, Math.max(1, value.intValue())));
                    });
                }
                // A definition may exist even if BR didn't detect any changes across global tiers.
                if (definitions.invoke(data) instanceof Map<?, ?> values) {
                    for (Object value : values.values()) {
                        if (value instanceof IChannelDefinition definition && definition.getChannel() != null)
                            channels.put(definition.getChannel(),
                                    new ChannelBounds(definition.getMinimumValue(), definition.getMaximumValue()));
                    }
                }
                return new TierInfo(Math.max(1, ((Number) maxTier.invoke(data)).intValue()), channels);
            });
            return info == null ? TierInfo.NONE : info;
        }
    }

    static void addBuilderMetadata(JsonObject data, ForgeDirection facing, int maxTier,
                                   Map<String, ChannelBounds> channels) {
        data.addProperty("controllerFacing", facing.name());
        data.addProperty("maxTier", Math.max(1, maxTier));
        JsonArray values = new JsonArray();
        new TreeMap<>(channels).forEach((name, bounds) ->
                values.add(object("name", name, "min", bounds.min(), "max", bounds.max())));
        data.add("channels", values);
    }

    static int[] sampleTiers(int maxTier) {
        int max = Math.max(1, maxTier);
        int[] tiers = new int[Math.min(MAX_TIERS, max)];
        for (int i = 0; i < tiers.length; i++)
            tiers[i] = max <= MAX_TIERS ? i + 1 : 1 + (int) Math.round(i * (max - 1L) / (double) (MAX_TIERS - 1));
        return tiers;
    }

    private record StructurePreview(JsonObject data, ItemStack controller) {}

    private static StructurePreview capturePreviews(String key, int index, CaptureRows rows,
                                                     BlockModelCapturer capturer, Set<String> links,
                                                     boolean gregtech, ForgeDirection facing, ItemStack trigger,
                                                     RendererTiers lookup, IConstructable prototype,
                                                     PreviewSetup setup, boolean resolveController) throws Exception {
        TierInfo initial = lookup == null ? TierInfo.NONE : lookup.read(prototype);
        Map<VisualState, JsonArray> modelCache = new HashMap<>();
        Preview first = rows.attempt(DOMAIN, key, index, "preview", () ->
                inPreviewWorld(gregtech, System.nanoTime() + PreviewBudget.TIMEOUT, world -> {
                    IConstructable placed = setup.place(world);
                    TierInfo tiers = initial;
                    if (lookup != null && placed != prototype && initial.maxTier() <= 1) {
                        TierInfo placedTiers = lookup.read(placed);
                        Map<String, ChannelBounds> channels = new HashMap<>(placedTiers.channels());
                        channels.putAll(initial.channels());
                        tiers = new TierInfo(placedTiers.maxTier(), channels);
                    }
                    BlockSnapshot blocks = rows.attempt(DOMAIN, key, index, "preview",
                            () -> construct(world, placed, trigger, 1, capturer, rows, modelCache), null);
                    ItemStack controller = !resolveController ? null : quietly(() -> world.stackAt(CONTROLLER_POS));
                    return new Preview(blocks, tiers, controller);
                }), null);
        TierInfo tiers = first == null ? initial : first.tiers();
        JsonObject data = failedPreview();
        if (first != null && first.blocks() != null) {
            VariantSummary summary = new VariantSummary(first.blocks(), links);
            if (first.blocks().hasVoxels() && tiers.maxTier() > 1) {
                long deadline = System.nanoTime() + VARIANT_TIME;
                PreviewBudget variantBudget = new PreviewBudget(deadline);
                for (int tier : sampleTiers(tiers.maxTier())) {
                    if (tier == 1) continue;
                    if (System.nanoTime() - deadline >= 0) break;
                    quietly(() -> {
                        BlockSnapshot blocks = inPreviewWorld(gregtech, deadline, world ->
                                construct(world, setup.place(world), trigger, tier, capturer, rows, modelCache));
                        summary.add(tier, blocks, variantBudget::work);
                        return null;
                    });
                }
            }
            data = summary.finish();
        }
        addBuilderMetadata(data, facing, tiers.maxTier(), tiers.channels());
        return new StructurePreview(data, first == null ? null : first.controller());
    }

    private static BlockSnapshot construct(PreviewWorld world, IConstructable constructable, ItemStack trigger,
                                           int tier, BlockModelCapturer capturer, CaptureRows rows,
                                           Map<VisualState, JsonArray> modelCache) throws Exception {
        ItemStack tierTrigger = trigger.copy();
        tierTrigger.stackSize = tier;
        constructable.construct(tierTrigger, false);
        world.budget.work();
        return world.snapshot(capturer, rows, modelCache);
    }

    static JsonObject failedPreview() {
        return object("dimensions", xyz(0, 0, 0), "totalBlocks", 0,
                "blockCounts", new JsonArray(), "previewOk", false);
    }

    private static JsonArray xyz(int x, int y, int z) {
        JsonArray result = new JsonArray();
        result.add(new JsonPrimitive(x));
        result.add(new JsonPrimitive(y));
        result.add(new JsonPrimitive(z));
        return result;
    }

    /** Null item keys still contribute to the bounds and total block count. */
    static JsonObject summarizeBlocks(Map<Position, String> blocks, ModelAt modelAt) throws Exception {
        return summarizeVariants(snapshot(blocks, modelAt), Map.of(), new LinkedHashSet<>());
    }

    static BlockSnapshot snapshot(Map<Position, String> blocks, ModelAt modelAt) throws Exception {
        return snapshot(blocks, modelAt, blocks.containsKey(CONTROLLER_POS), () -> {});
    }

    private static BlockSnapshot snapshot(Map<Position, String> blocks, ModelAt modelAt,
                                          boolean hasController, Runnable checkBudget) throws Exception {
        Map<String, Integer> counts = new TreeMap<>();
        int minX = Integer.MAX_VALUE, minY = minX, minZ = minX;
        int maxX = Integer.MIN_VALUE, maxY = maxX, maxZ = maxX;
        for (var entry : blocks.entrySet()) {
            checkBudget.run();
            Position p = entry.getKey();
            String item = entry.getValue();
            if (item != null) counts.merge(item, 1, Integer::sum);
            minX = Math.min(minX, p.x()); maxX = Math.max(maxX, p.x());
            minY = Math.min(minY, p.y()); maxY = Math.max(maxY, p.y());
            minZ = Math.min(minZ, p.z()); maxZ = Math.max(maxZ, p.z());
        }
        JsonArray rows = new JsonArray();
        counts.forEach((item, count) -> rows.add(object("item", item, "count", count)));
        boolean truncated = blocks.size() > MAX_VOXELS;
        JsonObject summary = object("dimensions", blocks.isEmpty() ? xyz(0, 0, 0)
                        : xyz(maxX - minX + 1, maxY - minY + 1, maxZ - minZ + 1),
                "totalBlocks", blocks.size(), "blockCounts", rows, "previewOk", true,
                "voxelsTruncated", truncated);
        if (hasController)
            summary.add("controllerPos", blocks.isEmpty() ? xyz(0, 0, 0)
                    : xyz(CONTROLLER_POS.x() - minX, CONTROLLER_POS.y() - minY, CONTROLLER_POS.z() - minZ));
        if (truncated) return new BlockSnapshot(summary, List.of(), Map.of());

        var orderedBlocks = blocks.entrySet().stream().sorted(Map.Entry.comparingByKey(VOXEL_ORDER)).toList();
        Map<PaletteKey, JsonArray> unique = new TreeMap<>(PALETTE_ORDER);
        Map<JsonArray, String> modelJson = new IdentityHashMap<>();
        List<Voxel> voxels = new ArrayList<>(orderedBlocks.size());
        for (var entry : orderedBlocks) {
            checkBudget.run();
            Position p = entry.getKey();
            PaletteKey key = null;
            if (entry.getValue() != null) {
                JsonArray model = modelAt.capture(p);
                // The capturer writes a fixed field order and keeps the render order within each pass.
                String canonical = model == null ? "null" : modelJson.computeIfAbsent(model, JsonArray::toString);
                key = new PaletteKey(entry.getValue(), canonical);
                unique.putIfAbsent(key, model);
            }
            voxels.add(new Voxel(p.x() - minX, p.y() - minY, p.z() - minZ, key));
        }
        checkBudget.run();
        return new BlockSnapshot(summary, voxels, unique);
    }

    static JsonObject summarizeVariants(BlockSnapshot first, Map<Integer, BlockSnapshot> candidates, Set<String> links) {
        VariantSummary summary = new VariantSummary(first, links);
        new TreeMap<>(candidates).forEach((tier, blocks) -> summary.add(tier, blocks, () -> {}));
        return summary.finish();
    }

    private static final class VariantSummary {
        private final JsonObject summary = new JsonObject();
        private final JsonArray palette = new JsonArray();
        private final JsonArray models = new JsonArray();
        private final JsonArray variants = new JsonArray();
        private final Map<PaletteKey, Integer> indices = new HashMap<>();
        private final List<BlockSnapshot> kept = new ArrayList<>();
        private final Set<String> links;

        VariantSummary(BlockSnapshot first, Set<String> links) {
            this.links = links;
            first.summary().entrySet().forEach(field -> summary.add(field.getKey(), field.getValue()));
            if (first.hasVoxels()) append(1, first, () -> {});
            else addLinks(first.summary().getAsJsonArray("blockCounts"), links, () -> {});
        }

        void add(int tier, BlockSnapshot blocks, Runnable checkTime) {
            if (tier <= 1 || kept.isEmpty() || !blocks.hasVoxels()) return;
            for (BlockSnapshot other : kept) if (blocks.sameLayout(other, checkTime)) return;
            append(tier, blocks, checkTime);
        }

        private void append(int tier, BlockSnapshot blocks, Runnable checkTime) {
            // Stage the entire tier so an expired deadline can't leave orphaned palette slots or links.
            Map<PaletteKey, Integer> added = new HashMap<>();
            JsonArray newItems = new JsonArray();
            JsonArray newModels = new JsonArray();
            blocks.models().forEach((key, model) -> {
                checkTime.run();
                if (indices.containsKey(key)) return;
                added.put(key, palette.size() + newItems.size());
                newItems.add(new JsonPrimitive(key.item()));
                newModels.add(model == null ? JsonNull.INSTANCE : model);
            });
            JsonArray voxels = new JsonArray();
            for (Voxel voxel : blocks.voxels()) {
                checkTime.run();
                if (voxel.key() == null) continue;
                Integer index = indices.get(voxel.key());
                voxels.add(new JsonPrimitive(voxel.x()));
                voxels.add(new JsonPrimitive(voxel.y()));
                voxels.add(new JsonPrimitive(voxel.z()));
                voxels.add(new JsonPrimitive(index == null ? added.get(voxel.key()) : index));
            }
            JsonObject shape = blocks.summary();
            JsonArray counts = shape.getAsJsonArray("blockCounts");
            Set<String> newLinks = new LinkedHashSet<>();
            addLinks(counts, newLinks, checkTime);
            checkTime.run();
            // Tier 1's sorted slots are assigned first, preserving its existing voxel indices.
            indices.putAll(added);
            palette.addAll(newItems);
            models.addAll(newModels);
            links.addAll(newLinks);
            kept.add(blocks);
            if (tier == 1) summary.add("voxels", voxels);
            JsonObject variant = object("tier", tier, "dimensions", shape.get("dimensions"),
                    "totalBlocks", shape.get("totalBlocks"), "blockCounts", counts, "voxels", voxels);
            if (shape.has("controllerPos")) variant.add("controllerPos", shape.get("controllerPos"));
            variants.add(variant);
        }

        private static void addLinks(JsonArray counts, Set<String> links, Runnable checkTime) {
            for (var count : counts) {
                checkTime.run();
                links.add(count.getAsJsonObject().get("item").getAsString());
            }
        }

        JsonObject finish() {
            if (!kept.isEmpty()) {
                summary.add("palette", palette);
                summary.add("models", models);
                if (kept.size() > 1) summary.add("variants", variants);
            }
            return summary;
        }
    }

    private static <T> T inPreviewWorld(boolean gregtech, long deadline, WorldAction<T> action) throws Exception {
        if (!gregtech) {
            try (PreviewWorld world = new PreviewWorld(deadline, false)) {
                return action.run(world);
            }
        }
        GregTechAPI.addDummyWorld(PreviewWorld.class); // GT tests exact class identity.
        boolean updates = RunnableMachineUpdate.isCurrentThreadEnabled();
        try {
            RunnableMachineUpdate.setCurrentThreadEnabled(false);
            try (PreviewWorld world = new PreviewWorld(deadline, true)) {
                return action.run(world);
            }
        } finally {
            RunnableMachineUpdate.setCurrentThreadEnabled(updates);
        }
    }

    private static IConstructable placeGregTech(PreviewWorld world, int id, IMetaTileEntity prototype,
                                                ItemStack controller) {
        EntityPlayer actor = new PreviewPlayer(world);
        actor.capabilities.isCreativeMode = true;
        actor.setPosition(0, 64, 2);
        ItemStack safe = controller.copy();
        if (!safe.getItem().onItemUse(safe, actor, world, 0, 64, 0, 0, 0, 0, 0))
            throw new IllegalStateException("Controller placement failed");
        if (!(world.getTileEntity(0, 64, 0) instanceof IGregTechTileEntity base))
            throw new IllegalStateException("Controller has no GregTech tile");
        base.setFrontFacing(ForgeDirection.SOUTH);
        IMetaTileEntity machine = base.getMetaTileEntity();
        if (base.getMetaTileID() != id || machine == prototype || machine == null
                || machine.getClass() != prototype.getClass() || !(machine instanceof IConstructable constructable))
            throw new IllegalStateException("Controller identity changed");
        return constructable;
    }

    /** Cooperative budget: also checked on reads, so failed/repeated placement loops are bounded. */
    static final class PreviewBudget {
        static final int MAX_BLOCKS = 131072, MAX_OPERATIONS = 1_500_000, RADIUS = 160;
        static final long TIMEOUT = TimeUnit.SECONDS.toNanos(5);
        private final long deadline;
        private int operations;
        private String exceeded;
        PreviewBudget(long deadline) { this.deadline = deadline; }
        void check(int x, int y, int z) {
            if (exceeded == null && (x < -RADIUS || x > RADIUS || y < 0 || y > 64 + RADIUS
                    || z < -RADIUS || z > RADIUS)) exceeded = "radius";
            work();
        }
        void chunk(int x, int z) {
            if (exceeded == null && (x < -RADIUS / 16 || x > RADIUS / 16 || z < -RADIUS / 16 || z > RADIUS / 16))
                exceeded = "radius";
            work();
        }
        void work() {
            if (exceeded == null && ++operations > MAX_OPERATIONS) exceeded = "operations";
            if (exceeded == null && System.nanoTime() - deadline >= 0) exceeded = "timeout";
            if (exceeded != null) throw new IllegalStateException("Structure preview exceeded budget: " + exceeded);
        }
        void blocks(int count) {
            if (exceeded == null && count > MAX_BLOCKS) exceeded = "blocks";
            work();
        }
    }

    private static final class PreviewPlayer extends EntityPlayer {
        PreviewPlayer(World world) { super(world, new GameProfile(new UUID(0, 0), "NeoNEIPreview")); }
        @Override public void addChatMessage(IChatComponent message) {}
        @Override public boolean canCommandSenderUseCommand(int level, String command) { return false; }
        @Override public ChunkCoordinates getPlayerCoordinates() { return new ChunkCoordinates(0, 0, 0); }
        @Override public void openGui(Object mod, int id, World world, int x, int y, int z) {}
    }

    /** Owns every block and tile; no real-world placement, chunk updates, lighting, or ticking. */
    private static final class PreviewWorld extends World implements AutoCloseable {
        private static final WorldSettings SETTINGS =
                new WorldSettings(1, WorldSettings.GameType.SURVIVAL, true, false, WorldType.DEFAULT);

        private record State(Block block, int meta) {}
        final PreviewBudget budget;
        private final boolean gregtech;
        private final Map<Position, State> blocks = new HashMap<>();
        private final Map<Position, TileEntity> tiles = new HashMap<>();

        PreviewWorld(long deadline, boolean gregtech) {
            super(new SaveHandlerMP(), "NeoNEIPreview", SETTINGS, new WorldProviderSurface(), new Profiler());
            this.budget = new PreviewBudget(deadline);
            this.gregtech = gregtech;
            provider.setDimension(Integer.MAX_VALUE);
            if (this.chunkProvider == null) this.chunkProvider = createChunkProvider();
        }

        @Override protected IChunkProvider createChunkProvider() {
            // No chunks are loaded or generated. The actual preview lives in the bounded maps.
            return new ChunkProviderClient(this) {
                @Override public boolean chunkExists(int x, int z) {
                    if (budget != null) budget.chunk(x, z);
                    return true;
                }
                @Override public Chunk provideChunk(int x, int z) {
                    if (budget != null) budget.chunk(x, z);
                    return super.provideChunk(x, z);
                }
                @Override public Chunk loadChunk(int x, int z) { return provideChunk(x, z); }
            };
        }
        @Override protected int func_152379_p() { return 0; }
        @Override public Entity getEntityByID(int id) { return null; }
        @Override public boolean spawnEntityInWorld(Entity entity) { return false; }
        @Override public void updateEntities() {}
        @Override public void markBlockRangeForRenderUpdate(int x, int y, int z, int endX, int endY, int endZ) {}
        @Override public boolean updateLightByType(EnumSkyBlock type, int x, int y, int z) { return true; }

        @Override public Block getBlock(int x, int y, int z) {
            budget.check(x, y, z);
            State state = blocks.get(new Position(x, y, z));
            return state == null ? Blocks.air : state.block();
        }
        @Override public int getBlockMetadata(int x, int y, int z) {
            budget.check(x, y, z);
            State state = blocks.get(new Position(x, y, z));
            return state == null ? 0 : state.meta();
        }
        @Override public boolean setBlock(int x, int y, int z, Block block, int meta, int flags) {
            budget.check(x, y, z);
            Position pos = new Position(x, y, z);
            tiles.remove(pos);
            if (block == Blocks.air) { blocks.remove(pos); return true; }
            budget.blocks(blocks.size() + (blocks.containsKey(pos) ? 0 : 1));
            blocks.put(pos, new State(block, meta));
            if (block.hasTileEntity(meta)) setTileEntity(x, y, z, block.createTileEntity(this, meta));
            return true;
        }
        @Override public boolean setBlockMetadataWithNotify(int x, int y, int z, int meta, int flags) {
            budget.check(x, y, z);
            Position pos = new Position(x, y, z);
            State state = blocks.get(pos);
            if (state == null) return false;
            blocks.put(pos, new State(state.block(), meta));
            return true;
        }
        @Override public TileEntity getTileEntity(int x, int y, int z) {
            budget.check(x, y, z);
            return tiles.get(new Position(x, y, z));
        }
        @Override public void setTileEntity(int x, int y, int z, TileEntity tile) {
            budget.check(x, y, z);
            if (tile == null) return;
            Position p = new Position(x, y, z);
            budget.blocks(tiles.size() + (tiles.containsKey(p) ? 0 : 1));
            tile.setWorldObj(this);
            tile.xCoord = x; tile.yCoord = y; tile.zCoord = z;
            tiles.put(p, tile);
        }
        @Override public void removeTileEntity(int x, int y, int z) {
            budget.check(x, y, z);
            tiles.remove(new Position(x, y, z));
        }
        void placeController(TileEntity tile, ItemStack hint) {
            Block block = tile.blockType;
            int meta = Math.max(0, tile.blockMetadata);
            if (block == null && validStack(hint) != null) {
                block = Block.getBlockFromItem(hint.getItem());
                meta = hint.getItemDamage();
            }
            if (block != null && block != Blocks.air) blocks.put(CONTROLLER_POS, new State(block, meta));
            setTileEntity(0, 64, 0, tile);
            tile.validate();
        }

        ItemStack stackAt(Position p) {
            budget.check(p.x(), p.y(), p.z());
            State state = blocks.get(p);
            if (state == null) return null;
            if (gregtech && tiles.get(p) instanceof IGregTechTileEntity base && base.getMetaTileEntity() != null)
                return validStack(base.getMetaTileEntity().getStackForm(1));
            Item item = Item.getItemFromBlock(state.block());
            return item == null ? null
                    : new ItemStack(item, 1, state.block().getDamageValue(this, p.x(), p.y(), p.z()));
        }

        BlockSnapshot snapshot(BlockModelCapturer capturer, CaptureRows rows,
                               Map<VisualState, JsonArray> captured) throws Exception {
            Map<Position, String> itemKeys = new HashMap<>(blocks.size());
            for (Position p : blocks.keySet()) {
                ItemStack stack = stackAt(p);
                itemKeys.put(p, stack == null ? null : StackSerializer.item(stack.copy()).key());
            }
            PreviewAccess access = new PreviewAccess(this);
            return StructureDomainCollector.snapshot(itemKeys, p -> {
                State state = blocks.get(p);
                VisualState key = gregtech && tiles.get(p) instanceof IGregTechTileEntity base
                        ? new VisualState(state.block(), state.meta(), base.getMetaTileID(), base.getFrontFacing())
                        : new VisualState(state.block(), state.meta(), -1, null);
                if (!captured.containsKey(key))
                    captured.put(key, capturer.capture(state.block(), access, p.x(), p.y(), p.z(), rows));
                return captured.get(key);
            }, blocks.containsKey(CONTROLLER_POS) || tiles.containsKey(CONTROLLER_POS), budget::work);
        }
        @Override public void close() { tiles.clear(); blocks.clear(); }
    }

    /** A view of the completed preview; GT renderers choose their real render pass for non-DummyWorld access. */
    private record PreviewAccess(PreviewWorld world) implements IBlockAccess {
        @Override public Block getBlock(int x, int y, int z) {
            world.budget.work();
            var state = world.blocks.get(new Position(x, y, z));
            return state == null ? Blocks.air : state.block();
        }
        @Override public int getBlockMetadata(int x, int y, int z) {
            world.budget.work();
            var state = world.blocks.get(new Position(x, y, z));
            return state == null ? 0 : state.meta();
        }
        @Override public TileEntity getTileEntity(int x, int y, int z) {
            world.budget.work();
            return world.tiles.get(new Position(x, y, z));
        }
        @Override public int getLightBrightnessForSkyBlocks(int x, int y, int z, int min) {
            return 0x00f000f0;
        }
        @Override public int isBlockProvidingPowerTo(int x, int y, int z, int side) {
            return getBlock(x, y, z).isProvidingStrongPower(this, x, y, z, side);
        }
        @Override public boolean isAirBlock(int x, int y, int z) {
            return getBlock(x, y, z).isAir(this, x, y, z);
        }
        @Override public BiomeGenBase getBiomeGenForCoords(int x, int z) { return BiomeGenBase.plains; }
        @Override public int getHeight() { return world.getHeight(); }
        @Override public boolean extendedLevelsInChunkCache() { return false; }
        @Override public boolean isSideSolid(int x, int y, int z, ForgeDirection side, boolean fallback) {
            return y < 0 || y >= getHeight() ? fallback : getBlock(x, y, z).isSideSolid(this, x, y, z, side);
        }
    }
}
