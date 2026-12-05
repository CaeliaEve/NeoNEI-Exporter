package com.neonei.exporter.capture;

import blockrenderer6343.client.world.ClientFakePlayer;
import blockrenderer6343.client.world.DummyWorld;
import com.google.gson.JsonArray;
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

    void collect(CaptureSession session, boolean localeOnly) throws Exception {
        IMetaTileEntity[] machines = session.game(rows -> GregTechAPI.METATILEENTITIES.clone());
        int[] ids = java.util.stream.IntStream.range(0, machines.length)
                .filter(id -> machines[id] instanceof IConstructable).toArray();
        session.batches(DOMAIN, ids.length, localeOnly ? 512 : 64, (index, rows) -> {
            int id = ids[index];
            rows.attempt(DOMAIN, "gregtech", id, "controller", () -> {
                controller(id, machines[id], rows, localeOnly);
                return null;
            }, null);
        });
    }

    private static void controller(int id, IMetaTileEntity machine, CaptureRows rows, boolean localeOnly)
            throws Exception {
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
                ? rows.attempt(DOMAIN, key, id, "preview", () -> preview(id, machine, controller, trigger), null) : null;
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
    static JsonObject summarizeBlocks(Map<Position, String> blocks) {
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

        Position origin = new Position(minX, minY, minZ);
        JsonArray palette = new JsonArray();
        Map<String, Integer> indices = new HashMap<>();
        for (String item : counts.keySet()) {
            indices.put(item, palette.size());
            palette.add(new JsonPrimitive(item));
        }
        JsonArray voxels = new JsonArray();
        var order = Comparator.comparingInt(Position::y).thenComparingInt(Position::z).thenComparingInt(Position::x);
        blocks.entrySet().stream().filter(entry -> entry.getValue() != null)
                .sorted(Map.Entry.comparingByKey(order)).forEachOrdered(entry -> {
                    Position p = entry.getKey();
                    voxels.add(new JsonPrimitive(p.x() - origin.x()));
                    voxels.add(new JsonPrimitive(p.y() - origin.y()));
                    voxels.add(new JsonPrimitive(p.z() - origin.z()));
                    voxels.add(new JsonPrimitive(indices.get(entry.getValue())));
                });
        summary.add("palette", palette);
        summary.add("voxels", voxels);
        return summary;
    }

    private static JsonObject preview(int id, IMetaTileEntity prototype, ItemStack controller, ItemStack trigger) {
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
                return world.summary();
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
        JsonObject summary() {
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
            return summarizeBlocks(itemKeys);
        }
        @Override public void close() { tiles.clear(); blocks.clear(); }
    }
}
