package com.vectras.fusion;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

public final class HostCpuAffinityTest {
    private static void write(Path path, String text) throws Exception {
        Files.createDirectories(path.getParent());
        Files.write(path, (text + "\n").getBytes(StandardCharsets.UTF_8));
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("fusion-cpu-test");
        try {
            Path status = root.resolve("status");
            write(status, "Cpus_allowed_list:\t0-7");
            for (int cpu = 0; cpu < 8; cpu++) {
                Path topology = root.resolve("cpu" + cpu);
                write(topology.resolve("cpufreq/cpuinfo_max_freq"), cpu < 4 ? "2200000" : "3200000");
            }
            if (!"4,5,6,7".equals(HostCpuAffinity.performanceCpus(status, root, 4))) {
                throw new AssertionError("Frequency fallback should select the four fastest CPUs");
            }
            if (!"f0".equals(HostCpuAffinity.hexMask("4,5,6,7"))
                    || !"17".equals(HostCpuAffinity.hexMask("0,1,2,4"))) {
                throw new AssertionError("Android taskset requires a hexadecimal CPU mask");
            }
            for (int cpu = 0; cpu < 8; cpu++) {
                write(root.resolve("cpu" + cpu + "/cpu_capacity"), cpu < 4 ? "1024" : "512");
            }
            write(status, "Cpus_allowed_list:\t0-2,4-7");
            if (!"0,1,2,4".equals(HostCpuAffinity.performanceCpus(status, root, 4))) {
                throw new AssertionError("Capacity ranking should respect the inherited cpuset");
            }
            write(status, "Cpus_allowed_list:\t4-7");
            if (!HostCpuAffinity.performanceCpus(status, root, 4).isEmpty()) {
                throw new AssertionError("Four already allowed CPUs need no affinity change");
            }
        } finally {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path path : (Iterable<Path>) files.sorted(Comparator.reverseOrder())::iterator) {
                    Files.delete(path);
                }
            }
        }
        System.out.println("Host CPU affinity tests passed");
    }
}
