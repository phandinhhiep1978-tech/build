package com.autobuilder;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtSizeTracker;
import net.minecraft.registry.Registries;
import net.minecraft.state.property.Property;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Doc .schem (Sponge v2/v3) va .litematic, giu day du block state (huong, half, axis...). */
final class Schem {
    record Placement(BlockPos pos, BlockState state) {}

    /** name co the co hoac khong co duoi file; thu "", .schem, .litematic. */
    static List<Placement> load(Path dir, String name, BlockPos origin) throws IOException {
        Path f = null;
        for (String ext : new String[]{"", ".schem", ".litematic"}) {
            Path c = dir.resolve(name + ext);
            if (Files.isRegularFile(c)) { f = c; break; }
        }
        if (f == null) throw new IOException("Khong thay " + name + " trong thu muc schematics");
        NbtCompound tag = NbtIo.readCompressed(f, NbtSizeTracker.ofUnlimitedBytes());
        List<Placement> out = f.toString().endsWith(".litematic") ? litematic(tag, origin) : sponge(tag, origin);
        out.sort(Comparator.comparingInt((Placement p) -> p.pos().getY())
                .thenComparingInt(p -> p.pos().getX()).thenComparingInt(p -> p.pos().getZ()));
        return out;
    }

    // ---------- Sponge .schem ----------
    private static List<Placement> sponge(NbtCompound tag, BlockPos origin) throws IOException {
        NbtCompound root = tag.getCompound("Schematic").orElse(tag);          // v3 boc trong "Schematic"
        int w = root.getShort("Width", (short) 0) & 0xFFFF;
        int l = root.getShort("Length", (short) 0) & 0xFFFF;
        NbtCompound blocks = root.getCompound("Blocks").orElse(root);          // v3: Blocks{Palette,Data}, v2: o goc
        NbtCompound pal = blocks.getCompound("Palette").orElse(new NbtCompound());
        byte[] data = blocks.getByteArray("Data").orElseGet(() -> blocks.getByteArray("BlockData").orElse(new byte[0]));
        if (w == 0 || l == 0 || data.length == 0) throw new IOException("File .schem khong hop le");

        Map<Integer, BlockState> map = new HashMap<>();
        for (String key : pal.getKeys()) {
            int br = key.indexOf('[');
            Map<String, String> props = new HashMap<>();
            if (br >= 0) for (String kv : key.substring(br + 1, key.length() - 1).split(",")) {
                String[] a = kv.split("=");
                if (a.length == 2) props.put(a[0], a[1]);
            }
            map.put(pal.getInt(key, 0), state(br >= 0 ? key.substring(0, br) : key, props));
        }

        List<Placement> out = new ArrayList<>();
        int i = 0, n = 0;
        while (i < data.length) {
            int v = 0, shift = 0, b;
            do { b = data[i++]; v |= (b & 0x7F) << shift; shift += 7; } while ((b & 0x80) != 0 && i < data.length);
            BlockState s = map.get(v);
            if (s != null && !s.isAir()) out.add(new Placement(origin.add(n % w, n / (w * l), (n / w) % l), s));
            n++;
        }
        return out;
    }

    // ---------- Litematica .litematic ----------
    private static List<Placement> litematic(NbtCompound tag, BlockPos origin) throws IOException {
        NbtCompound regions = tag.getCompound("Regions").orElseThrow(() -> new IOException("File .litematic khong hop le"));
        int mx = Integer.MAX_VALUE, my = Integer.MAX_VALUE, mz = Integer.MAX_VALUE;
        for (String k : regions.getKeys()) {
            int[] c = corner(regions.getCompoundOrEmpty(k));
            mx = Math.min(mx, c[0]); my = Math.min(my, c[1]); mz = Math.min(mz, c[2]);
        }

        List<Placement> out = new ArrayList<>();
        for (String k : regions.getKeys()) {
            NbtCompound r = regions.getCompoundOrEmpty(k);
            int[] c = corner(r);
            NbtCompound size = r.getCompoundOrEmpty("Size");
            int ax = Math.abs(size.getInt("x", 0)), ay = Math.abs(size.getInt("y", 0)), az = Math.abs(size.getInt("z", 0));

            NbtList pl = r.getListOrEmpty("BlockStatePalette");
            List<BlockState> pal = new ArrayList<>();
            for (int i = 0; i < pl.size(); i++) {
                NbtCompound e = pl.getCompoundOrEmpty(i);
                Map<String, String> props = new HashMap<>();
                NbtCompound pr = e.getCompoundOrEmpty("Properties");
                for (String pk : pr.getKeys()) props.put(pk, pr.getString(pk, ""));
                pal.add(state(e.getString("Name", "minecraft:air"), props));
            }
            long[] arr = r.getLongArray("BlockStates").orElse(new long[0]);
            int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, pal.size() - 1)));
            long mask = (1L << bits) - 1;

            for (long idx = 0, total = (long) ax * ay * az; idx < total; idx++) {
                long bit = idx * bits;
                int lo = (int) (bit >> 6), off = (int) (bit & 63);
                if (lo >= arr.length) break;
                long v = (arr[lo] >>> off) & mask;
                if (off + bits > 64 && lo + 1 < arr.length) v |= (arr[lo + 1] << (64 - off)) & mask;
                if (v >= pal.size()) continue;
                BlockState s = pal.get((int) v);
                if (s.isAir()) continue;
                int x = (int) (idx % ax), z = (int) ((idx / ax) % az), y = (int) (idx / ((long) ax * az));
                out.add(new Placement(origin.add(c[0] - mx + x, c[1] - my + y, c[2] - mz + z), s));
            }
        }
        return out;
    }

    /** Goc nho nhat cua mot region (Size co the am). */
    private static int[] corner(NbtCompound r) {
        NbtCompound p = r.getCompoundOrEmpty("Position"), s = r.getCompoundOrEmpty("Size");
        int sx = s.getInt("x", 0), sy = s.getInt("y", 0), sz = s.getInt("z", 0);
        return new int[]{p.getInt("x", 0) + (sx < 0 ? sx + 1 : 0), p.getInt("y", 0) + (sy < 0 ? sy + 1 : 0), p.getInt("z", 0) + (sz < 0 ? sz + 1 : 0)};
    }

    // ---------- chung ----------
    private static BlockState state(String name, Map<String, String> props) {
        Identifier id = Identifier.tryParse(name);
        BlockState s = (id == null ? Blocks.AIR : Registries.BLOCK.get(id)).getDefaultState();
        for (var e : props.entrySet()) {
            Property<?> p = s.getBlock().getStateManager().getProperty(e.getKey());
            if (p != null) s = with(s, p, e.getValue());
        }
        return s;
    }

    private static <T extends Comparable<T>> BlockState with(BlockState s, Property<T> p, String v) {
        return p.parse(v).map(x -> s.with(p, x)).orElse(s);
    }
}
