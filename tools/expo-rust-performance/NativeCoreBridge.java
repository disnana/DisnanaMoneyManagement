package com.disnana.manechan.nativeapp;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Host-only runner for the same JNI symbols used by the Native Android application. */
class NativeCoreBridge {
    private static native long buildNative(byte[] packet);
    private static native void releaseNative(long handle);
    private static native long[] cashFlowNative(long handle, String from, String through);
    private static native int[] searchNative(long handle, String query, int kind, String from, String through, int offset, int limit);

    public static void main(String[] args) throws Exception {
        System.load(Path.of(args[0]).toAbsolutePath().toString());
        byte[] packet = Files.readAllBytes(Path.of(args[1]));
        String[][] queries = Files.readAllLines(Path.of(args[2])).stream().map(line -> line.split("\t", -1)).toArray(String[][]::new);
        long[] buildTimes = new long[11];
        long[] queryTimes = new long[11];
        for (int sample = 0; sample < buildTimes.length; sample++) {
            long start = System.nanoTime();
            long handle = buildNative(packet);
            buildTimes[sample] = System.nanoTime() - start;
            try {
                long elapsed = 0;
                for (String[] query : queries) {
                    String actual;
                    if (query[0].equals("flow")) {
                        start = System.nanoTime();
                        long[] result = cashFlowNative(handle, query[1], query[2]);
                        elapsed += System.nanoTime() - start;
                        actual = Arrays.toString(result);
                    } else {
                        int kind = Integer.parseInt(query[2]);
                        int offset = Integer.parseInt(query[5]);
                        int limit = Integer.parseInt(query[6]);
                        start = System.nanoTime();
                        int[] result = searchNative(handle, query[1], kind, query[3], query[4], offset, limit);
                        elapsed += System.nanoTime() - start;
                        actual = Arrays.toString(result);
                    }
                    if (!actual.equals(query[query.length - 1])) {
                        throw new AssertionError(Arrays.toString(query) + " returned " + actual);
                    }
                }
                queryTimes[sample] = elapsed;
            } finally {
                releaseNative(handle);
            }
        }
        Arrays.sort(buildTimes);
        Arrays.sort(queryTimes);
        System.out.printf(java.util.Locale.ROOT,
            "{\"jniBuildMedianMs\":%.6f,\"jniQueryBatchMedianMs\":%.6f,\"parityCases\":%d}%n",
            buildTimes[5] / 1e6, queryTimes[5] / 1e6, queries.length);
    }
}
