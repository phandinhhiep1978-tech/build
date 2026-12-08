package com.autobuilder;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.World;

import java.util.*;
import java.util.function.Predicate;

/** A* tren luoi block: di bo, nhay 1 block, roi toi da 3 block. Khong di cheo, khong dao/bac. */
final class Path3 {
    private static final class Node {
        final BlockPos pos; final double g, f; final Node parent;
        Node(BlockPos pos, double g, double f, Node parent) { this.pos = pos; this.g = g; this.f = f; this.parent = parent; }
    }

    private static final Direction[] DIRS = {Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};
    private static final int MAX_NODES = 30000;

    /** @return danh sach o can di qua (khong gom o dau), hoac null neu khong co duong. */
    static List<BlockPos> find(World w, BlockPos start, Predicate<BlockPos> goal, BlockPos hint) {
        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(n -> n.f));
        Map<BlockPos, Double> best = new HashMap<>();
        open.add(new Node(start, 0, 0, null));
        best.put(start, 0.0);
        int visited = 0;
        while (!open.isEmpty() && visited++ < MAX_NODES) {
            Node cur = open.poll();
            if (cur.g > best.getOrDefault(cur.pos, Double.MAX_VALUE)) continue;
            if (goal.test(cur.pos)) {
                LinkedList<BlockPos> path = new LinkedList<>();
                for (Node n = cur; n.parent != null; n = n.parent) path.addFirst(n.pos);
                return path;
            }
            for (BlockPos nb : neighbors(w, cur.pos)) {
                double g = cur.g + 1 + Math.abs(nb.getY() - cur.pos.getY()) * 0.5;
                if (g < best.getOrDefault(nb, Double.MAX_VALUE)) {
                    best.put(nb, g);
                    double h = Math.abs(nb.getX() - hint.getX()) + Math.abs(nb.getY() - hint.getY()) + Math.abs(nb.getZ() - hint.getZ());
                    open.add(new Node(nb, g, g + Math.max(0, h - 3), cur)); // -3: muc tieu chi can den gan
                }
            }
        }
        return null;
    }

    private static List<BlockPos> neighbors(World w, BlockPos p) {
        List<BlockPos> out = new ArrayList<>(4);
        for (Direction d : DIRS) {
            BlockPos s = p.offset(d);
            if (!clear(w, s)) {
                BlockPos u = s.up();                      // nhay len 1 block
                if (clear(w, u) && passable(w, p.up(2)) && ground(w, u)) out.add(u);
            } else if (ground(w, s)) {
                out.add(s);
            } else {
                for (int k = 1; k <= 3; k++) {            // roi xuong
                    BlockPos t = s.down(k);
                    if (!clear(w, t)) break;
                    if (ground(w, t)) { out.add(t); break; }
                }
            }
        }
        return out;
    }

    static boolean passable(World w, BlockPos p) {
        var s = w.getBlockState(p);
        return s.getCollisionShape(w, p).isEmpty() && s.getFluidState().isEmpty();
    }

    private static boolean clear(World w, BlockPos p) { return passable(w, p) && passable(w, p.up()); }

    private static boolean ground(World w, BlockPos p) {
        var s = w.getBlockState(p.down());
        return !s.getCollisionShape(w, p.down()).isEmpty() && s.getFluidState().isEmpty();
    }
}
