package com.autobuilder;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.block.BlockState;
import net.minecraft.item.Item;
import net.minecraft.item.ItemPlacementContext;
import net.minecraft.item.ItemStack;
import net.minecraft.state.property.Property;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.io.IOException;
import java.util.*;
import java.util.function.Predicate;

/**
 * /ab goto <x> <y> <z>          di toi toa do
 * /ab build <ten> [x y z]       xay .schem / .litematic trong .minecraft/schematics (mac dinh tai cho dang dung)
 * /ab stop                      dung
 * Block can xay phai co san trong hotbar.
 */
public class AutoBuilder implements ClientModInitializer {
    private enum Mode { IDLE, GOTO, BUILD }

    private Mode mode = Mode.IDLE;
    private Predicate<BlockPos> goal;
    private BlockPos hint;
    private List<BlockPos> path;
    private int idx, stuck, aim, cooldown;

    private final List<Schem.Placement> todo = new ArrayList<>();
    private final Set<BlockPos> skipped = new HashSet<>();
    private final Map<BlockPos, Integer> tries = new HashMap<>();
    private Schem.Placement target;
    private Plan plan;

    private record Plan(BlockHitResult hit, float yaw, float pitch) {}

    // Chi so sanh cac thuoc tinh do cach dat quyet dinh (huong, nua tren/duoi, truc...)
    private static final Set<String> ORIENT = Set.of("facing", "axis", "half", "type", "rotation", "face", "orientation", "hinge", "attachment");
    private static final float[] YAWS = {0, 90, 180, 270};
    private static final float[] PITCHES = {0, 90, -90};

    @Override public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        ClientCommandRegistrationCallback.EVENT.register((d, reg) -> d.register(ClientCommandManager.literal("ab")
                .then(ClientCommandManager.literal("stop").executes(c -> { stop(MinecraftClient.getInstance(), "Da dung."); return 1; }))
                .then(ClientCommandManager.literal("goto")
                        .then(ClientCommandManager.argument("x", IntegerArgumentType.integer())
                        .then(ClientCommandManager.argument("y", IntegerArgumentType.integer())
                        .then(ClientCommandManager.argument("z", IntegerArgumentType.integer()).executes(c -> {
                            BlockPos dest = new BlockPos(IntegerArgumentType.getInteger(c, "x"),
                                    IntegerArgumentType.getInteger(c, "y"), IntegerArgumentType.getInteger(c, "z"));
                            reset(); mode = Mode.GOTO; hint = dest; goal = dest::equals;
                            say("Di toi " + dest.toShortString());
                            return 1;
                        })))))
                .then(ClientCommandManager.literal("build")
                        .then(ClientCommandManager.argument("name", StringArgumentType.string())
                                .executes(c -> build(c, null))
                                .then(ClientCommandManager.argument("x", IntegerArgumentType.integer())
                                .then(ClientCommandManager.argument("y", IntegerArgumentType.integer())
                                .then(ClientCommandManager.argument("z", IntegerArgumentType.integer()).executes(c -> build(c,
                                        new BlockPos(IntegerArgumentType.getInteger(c, "x"),
                                                IntegerArgumentType.getInteger(c, "y"), IntegerArgumentType.getInteger(c, "z"))))))))))
        );
    }

    private int build(CommandContext<FabricClientCommandSource> c, BlockPos origin) {
        MinecraftClient mc = MinecraftClient.getInstance();
        String name = StringArgumentType.getString(c, "name");
        try {
            var list = Schem.load(FabricLoader.getInstance().getGameDir().resolve("schematics"), name,
                    origin != null ? origin : mc.player.getBlockPos());
            reset(); todo.addAll(list); mode = Mode.BUILD;
            say("Bat dau xay " + list.size() + " block.");
        } catch (IOException | RuntimeException e) {
            say("Loi doc " + name + ": " + e.getMessage());
        }
        return 1;
    }

    private void reset() { path = null; idx = stuck = aim = cooldown = 0; target = null; plan = null; todo.clear(); skipped.clear(); tries.clear(); }

    private void stop(MinecraftClient c, String why) { mode = Mode.IDLE; reset(); release(c); say(why); }

    private void say(String s) {
        var p = MinecraftClient.getInstance().player;
        if (p != null) p.sendMessage(Text.literal("[AB] " + s), false);
    }

    private void release(MinecraftClient c) {
        c.options.forwardKey.setPressed(false);
        c.options.jumpKey.setPressed(false);
    }

    private void tick(MinecraftClient c) {
        if (mode == Mode.IDLE || c.player == null || c.world == null) return;
        if (c.currentScreen != null) { release(c); return; }
        ClientPlayerEntity pl = c.player;

        if (mode == Mode.BUILD && target == null && !pick(c)) return;
        if (cooldown > 0) { cooldown--; release(c); return; }
        if (goal.test(pl.getBlockPos())) {
            release(c);
            if (mode == Mode.GOTO) { stop(c, "Da toi noi."); return; }
            place(c, pl);
            return;
        }
        follow(c, pl);
    }

    /** Chon block can dat tiep theo. false = da het viec (da dung). */
    private boolean pick(MinecraftClient c) {
        for (var p : todo) {
            if (skipped.contains(p.pos())) continue;
            var s = c.world.getBlockState(p.pos());
            if (s.isOf(p.state().getBlock())) continue;
            if (!s.isReplaceable()) { skipped.add(p.pos()); continue; } // shortcut: khong tu dao block vuong
            if (!hasSupport(c, p.pos())) continue;                  // chua co block de dat vao, de sau
            target = p; plan = null;
            BlockPos t = p.pos();
            hint = t;
            goal = n -> !n.equals(t) && !n.up().equals(t) && n.getSquaredDistance(t) <= 9;
            path = null;
            return true;
        }
        stop(c, "Xong. Bo qua " + skipped.size() + " block bi vuong.");
        return false;
    }

    private boolean hasSupport(MinecraftClient c, BlockPos t) {
        for (Direction d : Direction.values()) if (solid(c, t.offset(d))) return true;
        return false;
    }

    private static boolean solid(MinecraftClient c, BlockPos n) {
        var s = c.world.getBlockState(n);
        return !s.getCollisionShape(c.world, n).isEmpty() && s.getFluidState().isEmpty();
    }

    /**
     * Thu cac cach dat (mat bam, nua tren/duoi, huong nhin) va hoi chinh block xem no se ra state nao
     * (getPlacementState), chon cach cho ra dung huong can xay (hopper, observer, stairs, piston...).
     */
    private Plan makePlan(MinecraftClient c, ClientPlayerEntity pl, ItemStack st, Schem.Placement t) {
        float oy = pl.getYaw(), op = pl.getPitch();
        Plan fallback = null;
        try {
            for (Direction d : Direction.values()) {
                BlockPos n = t.pos().offset(d);
                if (!solid(c, n)) continue;
                Direction face = d.getOpposite();
                Vec3d base = Vec3d.ofCenter(n).add(Vec3d.of(face.getVector()).multiply(0.5));
                for (double dy : face.getAxis() == Direction.Axis.Y ? new double[]{0} : new double[]{-0.25, 0.25}) {
                    BlockHitResult hit = new BlockHitResult(base.add(0, dy, 0), face, n, false);
                    for (float yaw : YAWS) for (float pitch : PITCHES) {
                        pl.setYaw(yaw); pl.setPitch(pitch);
                        BlockState r = t.state().getBlock().getPlacementState(
                                new ItemPlacementContext(c.world, pl, Hand.MAIN_HAND, st, hit));
                        if (r == null) continue;
                        Plan p = new Plan(hit, yaw, pitch);
                        if (fallback == null) fallback = p;
                        if (matches(t.state(), r)) return p;
                    }
                }
            }
        } finally { pl.setYaw(oy); pl.setPitch(op); }
        return fallback; // khong cach nao ra dung huong: dat theo cach dau tien
    }

    private static boolean matches(BlockState want, BlockState got) {
        for (Property<?> p : want.getProperties())
            if (ORIENT.contains(p.getName()) && got.contains(p) && !want.get(p).equals(got.get(p))) return false;
        return true;
    }

    private void place(MinecraftClient c, ClientPlayerEntity pl) {
        Item item = target.state().getBlock().asItem();
        int slot = -1;
        for (int i = 0; i < 9; i++) if (pl.getInventory().getStack(i).isOf(item)) { slot = i; break; }
        if (slot < 0) { stop(c, "Thieu " + item.getName().getString() + " trong hotbar."); return; }
        pl.getInventory().setSelectedSlot(slot);

        if (plan == null) plan = makePlan(c, pl, pl.getInventory().getStack(slot), target);
        if (plan == null) { skipped.add(target.pos()); target = null; return; }
        pl.setYaw(plan.yaw()); pl.setPitch(plan.pitch());
        if (aim++ < 1) return;                         // 1 tick xoay, tick sau moi dat
        aim = 0; cooldown = 3;
        c.interactionManager.interactBlock(pl, Hand.MAIN_HAND, plan.hit());
        pl.swingHand(Hand.MAIN_HAND);
        if (tries.merge(target.pos(), 1, Integer::sum) >= 5) skipped.add(target.pos()); // server tu choi nhieu lan
        target = null; plan = null;
    }

    private void follow(MinecraftClient c, ClientPlayerEntity pl) {
        if (path == null) {
            path = Path3.find(c.world, pl.getBlockPos(), goal, hint);
            idx = stuck = 0;
            if (path == null) { stop(c, "Khong tim duoc duong."); return; }
        }
        while (idx < path.size() && reached(pl, path.get(idx))) { idx++; stuck = 0; }
        if (idx >= path.size()) { path = null; return; }
        if (++stuck > 80) { path = null; return; }     // ket -> tim lai duong

        BlockPos nx = path.get(idx);
        look(pl, new Vec3d(nx.getX() + 0.5, pl.getEyeY(), nx.getZ() + 0.5));
        c.options.forwardKey.setPressed(true);
        c.options.jumpKey.setPressed(nx.getY() > pl.getBlockY() && pl.isOnGround());
    }

    private static boolean reached(ClientPlayerEntity pl, BlockPos n) {
        return Math.hypot(pl.getX() - (n.getX() + 0.5), pl.getZ() - (n.getZ() + 0.5)) < 0.35
                && Math.abs(pl.getY() - n.getY()) <= 1;
    }

    private static void look(ClientPlayerEntity pl, Vec3d at) {
        Vec3d e = pl.getEyePos();
        double dx = at.x - e.x, dy = at.y - e.y, dz = at.z - e.z;
        pl.setYaw((float) (Math.toDegrees(Math.atan2(dz, dx)) - 90));
        pl.setPitch((float) -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz))));
    }
}
