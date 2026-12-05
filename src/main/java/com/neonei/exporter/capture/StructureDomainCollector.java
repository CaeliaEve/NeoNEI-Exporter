package com.neonei.exporter.capture;

import blockrenderer6343.client.world.ClientFakePlayer;
import blockrenderer6343.client.world.DummyWorld;
import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.gtnewhorizon.structurelib.StructureLibAPI;
import com.gtnewhorizon.structurelib.alignment.constructable.IConstructable;
import com.mojang.authlib.GameProfile;
import cpw.mods.fml.common.Loader;
import gregtech.api.GregTechAPI;
import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.threads.RunnableMachineUpdate;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.*;
import java.util.concurrent.TimeUnit;

import static com.neonei.exporter.capture.CaptureRows.object;

final class StructureDomainCollector {
    private static final String DOMAIN = "structures";
    private static final int MAX_VOXELS = 16384;
    private static final Position CONTROLLER_POS = new Position(0, 64, 0);

    record Position(int x, int y, int z) {}
    private record PaletteKey(String item, String modelJson) {}
    private record VisualState(Block block, int meta, int mteId, ForgeDirection frontFacing) {}

    @FunctionalInterface
    interface ModelAt {
        JsonArray capture(Position p) throws Exception;
    }

    void collect(CaptureSession session, boolean localeOnly) throws Exception {
        IMetaTileEntity[] machines = session.game(rows -> GregTechAPI.METATILEENTITIES.clone());
        int[] ids = java.util.stream.IntStream.range(0, machines.length)
                .filter(id -> machines[id] instanceof IConstructable).toArray();
        try (BlockModelCapturer capturer = localeOnly ? null : new BlockModelCapturer()) {
            session.batches(DOMAIN, ids.length, localeOnly ? 512 : 64, (index, rows) -> {
                int id = ids[index];
                rows.attempt(DOMAIN, "gregtech", id, "controller", () -> {
                    controller(id, machines[id], rows, localeOnly, capturer);
                    return null;
                }, null);
            });
        }
    }

    private static void controller(int id, IMetaTileEntity machine, CaptureRows rows, boolean localeOnly,
                                   BlockModelCapturer capturer) throws Exception {
        ItemStack controller = machine.getStackForm(1).copy();
        String recordId = Integer.toString(id);
        String name = rows.attempt(DOMAIN, recordId, id, "name", () -> controller.copy().getDisplayName(), recordId);
        ItemStack trigger = new ItemStack(StructureLibAPI.getDefaultHologramItem(), 1);
        String[] description = rows.attempt(DOMAIN, recordId, id, "description",
                () -> ((IConstructable) machine).getStructureDescription(trigger.copy()), new String[0]);
        JsonArray tooltip = DomainRows.strings(description);
        if (localeOnly) {
            DomainRows.locale(rows, DOMAIN, recordId, name, tooltip);
            return;
        }
        Set<String> links = new LinkedHashSet<>();
        String key = DomainRows.link(links, controller);
        JsonObject preview = Loader.isModLoaded("blockrenderer6343")
                ? rows.attempt(DOMAIN, key, id, "preview",
                        () -> preview(id, machine, controller, trigger, capturer, rows), null) : null;
        JsonObject data = preview == null ? failedPreview() : preview;
        if (preview != null) for (var count : preview.getAsJsonArray("blockCounts"))
            links.add(count.getAsJsonObject().get("item").getAsString());
        data.addProperty("mteId", id);
        data.addProperty("controller", key);
        data.add("description", tooltip);
        DomainRows.emit(rows, DomainRows.record(DOMAIN, recordId, name, name + " " + key + " " + tooltip,
                links, data), tooltip);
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
        Map<String, Integer> counts = new TreeMap<>();
        int minX = Integer.MAX_VALUE, minY = minX, minZ = minX;
        int maxX = Integer.MIN_VALUE, maxY = maxX, maxZ = maxX;
        int resolved = 0;
        for (var entry : blocks.entrySet()) {
            Position p = entry.getKey();
            String item = entry.getValue();
            if (item != null) {
                counts.merge(item, 1, Integer::sum);
                resolved++;
            }
            minX = Math.min(minX, p.x()); maxX = Math.max(maxX, p.x());
            minY = Math.min(minY, p.y()); maxY = Math.max(maxY, p.y());
            minZ = Math.min(minZ, p.z()); maxZ = Math.max(maxZ, p.z());
        }
        JsonArray rows = new JsonArray();
        counts.forEach((item, count) -> rows.add(object("item", item, "count", count)));
        boolean truncated = resolved > MAX_VOXELS;
        JsonObject summary = object("dimensions", blocks.isEmpty() ? xyz(0, 0, 0)
                        : xyz(maxX - minX + 1, maxY - minY + 1, maxZ - minZ + 1),
                "totalBlocks", blocks.size(), "blockCounts", rows, "previewOk", true,
                "voxelsTruncated", truncated);
        if (blocks.containsKey(CONTROLLER_POS))
            summary.add("controllerPos", xyz(CONTROLLER_POS.x() - minX, CONTROLLER_POS.y() - minY,
                    CONTROLLER_POS.z() - minZ));
        if (truncated) return summary;

        var order = Comparator.comparingInt(Position::y).thenComparingInt(Position::z).thenComparingInt(Position::x);
        var orderedBlocks = blocks.entrySet().stream().filter(entry -> entry.getValue() != null)
                .sorted(Map.Entry.comparingByKey(order)).toList();
        Map<PaletteKey, JsonArray> unique = new TreeMap<>(
                Comparator.comparing(PaletteKey::item).thenComparing(PaletteKey::modelJson));
        Map<JsonArray, String> modelJson = new IdentityHashMap<>();
        List<PaletteKey> assignments = new ArrayList<>(orderedBlocks.size());
        for (var entry : orderedBlocks) {
            JsonArray model = modelAt.capture(entry.getKey());
            // The capturer writes a fixed field order and keeps the render order within each pass.
            String canonical = model == null ? "null" : modelJson.computeIfAbsent(model, JsonArray::toString);
            PaletteKey key = new PaletteKey(entry.getValue(), canonical);
            unique.putIfAbsent(key, model);
            assignments.add(key);
        }

        JsonArray palette = new JsonArray();
        JsonArray models = new JsonArray();
        Map<PaletteKey, Integer> indices = new HashMap<>();
        unique.forEach((key, model) -> {
            indices.put(key, palette.size());
            palette.add(new JsonPrimitive(key.item()));
            models.add(model == null ? JsonNull.INSTANCE : model);
        });
        JsonArray voxels = new JsonArray();
        for (int i = 0; i < orderedBlocks.size(); i++) {
            Position p = orderedBlocks.get(i).getKey();
            voxels.add(new JsonPrimitive(p.x() - minX));
            voxels.add(new JsonPrimitive(p.y() - minY));
            voxels.add(new JsonPrimitive(p.z() - minZ));
            voxels.add(new JsonPrimitive(indices.get(assignments.get(i))));
        }
        summary.add("palette", palette);
        summary.add("models", models);
        summary.add("voxels", voxels);
        return summary;
    }

    private static JsonObject preview(int id, IMetaTileEntity prototype, ItemStack controller, ItemStack trigger,
                                      BlockModelCapturer capturer, CaptureRows rows) throws Exception {
        GregTechAPI.addDummyWorld(PreviewWorld.class); // GT tests exact class identity.
        boolean updates = RunnableMachineUpdate.isCurrentThreadEnabled();
        try {
            RunnableMachineUpdate.setCurrentThreadEnabled(false);
            try (PreviewWorld world = new PreviewWorld()) {
                ClientFakePlayer actor = new ClientFakePlayer(world, new GameProfile(new UUID(0, 0), "NeoNEIPreview"));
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
                constructable.construct(trigger.copy(), false);
                world.budget.check(0, 64, 0);
                return world.summary(capturer, rows);
            }
        } finally {
            RunnableMachineUpdate.setCurrentThreadEnabled(updates);
        }
    }

    /** Cooperative budget: also checked on reads, so failed/repeated placement loops are bounded. */
    static final class PreviewBudget {
        static final int MAX_BLOCKS = 65536, MAX_OPERATIONS = 400000, RADIUS = 80;
        private final long deadline;
        private int operations;
        private String exceeded;
        PreviewBudget(long deadline) { this.deadline = deadline; }
        void check(int x, int y, int z) {
            if (exceeded == null) {
                if (x < -RADIUS || x > RADIUS || y < 0 || y > 64 + RADIUS || z < -RADIUS || z > RADIUS)
                    exceeded = "radius";
                else if (++operations > MAX_OPERATIONS) exceeded = "operations";
                else if (System.nanoTime() - deadline >= 0) exceeded = "timeout";
            }
            if (exceeded != null) throw new IllegalStateException("Structure preview exceeded budget: " + exceeded);
        }
        void blocks(int count) {
            if (exceeded == null && count > MAX_BLOCKS) exceeded = "blocks";
            check(0, 64, 0);
        }
    }

    /** Owns every block and tile; no real-world placement, chunk updates, lighting, or ticking. */
    private static final class PreviewWorld extends DummyWorld implements AutoCloseable {
        private record State(Block block, int meta) {}
        final PreviewBudget budget = new PreviewBudget(System.nanoTime() + TimeUnit.SECONDS.toNanos(2));
        private final Map<Position, State> blocks = new HashMap<>();
        private final Map<Position, TileEntity> tiles = new HashMap<>();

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
            tile.setWorldObj(this);
            tile.xCoord = x; tile.yCoord = y; tile.zCoord = z;
            tiles.put(new Position(x, y, z), tile);
        }
        @Override public void removeTileEntity(int x, int y, int z) {
            budget.check(x, y, z);
            tiles.remove(new Position(x, y, z));
        }
        @Override public Chunk getChunkFromChunkCoords(int x, int z) {
            // DummyWorld's constructor can request chunks before instance fields are initialized.
            if (budget != null) budget.check(x * 16, 64, z * 16);
            return super.getChunkFromChunkCoords(x, z);
        }
        JsonObject summary(BlockModelCapturer capturer, CaptureRows rows) throws Exception {
            Map<Position, String> itemKeys = new HashMap<>();
            for (var entry : blocks.entrySet()) {
                Position p = entry.getKey(); State s = entry.getValue();
                budget.check(p.x(), p.y(), p.z());
                TileEntity tile = tiles.get(p);
                ItemStack stack = null;
                if (tile instanceof IGregTechTileEntity base && base.getMetaTileEntity() != null) {
                    stack = base.getMetaTileEntity().getStackForm(1);
                } else {
                    Item item = Item.getItemFromBlock(s.block());
                    if (item != null) stack = new ItemStack(item, 1, s.block().getDamageValue(this, p.x(), p.y(), p.z()));
                }
                itemKeys.put(p, stack == null || stack.getItem() == null ? null : StackSerializer.item(stack.copy()).key());
            }
            PreviewAccess access = new PreviewAccess(this);
            Map<VisualState, JsonArray> captured = new HashMap<>();
            return summarizeBlocks(itemKeys, p -> CaptureRows.isolate(() -> {
                State state = blocks.get(p);
                VisualState key = tiles.get(p) instanceof IGregTechTileEntity base
                        ? new VisualState(state.block(), state.meta(), base.getMetaTileID(), base.getFrontFacing())
                        : new VisualState(state.block(), state.meta(), -1, null);
                if (!captured.containsKey(key))
                    captured.put(key, capturer.capture(state.block(), access, p.x(), p.y(), p.z(), rows));
                return captured.get(key);
            }, failure -> {}, null));
        }
        @Override public void close() { tiles.clear(); blocks.clear(); }
    }

    /** A view of the completed preview; GT renderers choose their real render pass for non-DummyWorld access. */
    private record PreviewAccess(PreviewWorld world) implements IBlockAccess {
        @Override public Block getBlock(int x, int y, int z) {
            var state = world.blocks.get(new Position(x, y, z));
            return state == null ? Blocks.air : state.block();
        }
        @Override public int getBlockMetadata(int x, int y, int z) {
            var state = world.blocks.get(new Position(x, y, z));
            return state == null ? 0 : state.meta();
        }
        @Override public TileEntity getTileEntity(int x, int y, int z) {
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
