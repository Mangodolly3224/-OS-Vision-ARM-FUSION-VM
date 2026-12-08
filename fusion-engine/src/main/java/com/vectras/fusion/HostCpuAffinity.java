package com.vectras.fusion;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.Collectors;

final class HostCpuAffinity {
    private HostCpuAffinity() {}

    static String performanceCpus(Path status, Path topology, int count) throws IOException {
        String allowed = field(status, "Cpus_allowed_list:");
        TreeSet<Integer> cpus = new TreeSet<>();
        for (String range : allowed.split(",")) {
            String[] bounds = range.split("-", 2);
            int first = Integer.parseInt(bounds[0]);
            int last = bounds.length == 2 ? Integer.parseInt(bounds[1]) : first;
            if (first < 0 || last < first || last > 4095) throw new IOException("Invalid CPU list");
            for (int cpu = first; cpu <= last; cpu++) cpus.add(cpu);
        }
        if (cpus.size() <= count) return "";
        List<Cpu> ranked;
        try {
            ranked = rank(topology, cpus, "cpu_capacity");
        } catch (IOException ignored) {
            ranked = rank(topology, cpus, "cpufreq/cpuinfo_max_freq");
        }
        if (ranked.get(0).score == ranked.get(ranked.size() - 1).score) return "";
        return ranked.subList(0, count).stream().map(cpu -> Integer.toString(cpu.id))
                .collect(Collectors.joining(","));
    }

    static String field(Path status, String key) throws IOException {
        for (String line : Files.readAllLines(status)) {
            if (line.startsWith(key)) return line.substring(key.length()).trim();
        }
        throw new IOException(key + " unavailable");
    }

    static String hexMask(String cpus) {
        BigInteger mask = BigInteger.ZERO;
        for (String cpu : cpus.split(",")) mask = mask.setBit(Integer.parseInt(cpu));
        return mask.toString(16);
    }

    private static List<Cpu> rank(Path topology, Iterable<Integer> allowed, String metric)
            throws IOException {
        List<Cpu> cpus = new ArrayList<>();
        for (int id : allowed) {
            Path path = topology.resolve("cpu" + id).resolve(metric);
            long score = Long.parseLong(Files.readAllLines(path).get(0).trim());
            cpus.add(new Cpu(id, score));
        }
        cpus.sort(Comparator.comparingLong((Cpu cpu) -> cpu.score).reversed());
        return cpus;
    }

    private static final class Cpu {
        final int id;
        final long score;

        Cpu(int id, long score) {
            this.id = id;
            this.score = score;
        }
    }
}
