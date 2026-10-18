package com.zhuoyu.delivery.datasteward.filedelivery;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.Objects;
import java.util.concurrent.locks.LockSupport;

final class FileDeliveryBandwidthLimiter {

    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    private final long bytesPerSecond;
    private long nextAvailableNanos;

    FileDeliveryBandwidthLimiter(long bytesPerSecond) {
        if (bytesPerSecond < 0L) {
            throw new IllegalArgumentException("bytes per second must not be negative");
        }
        this.bytesPerSecond = bytesPerSecond;
    }

    InputStream wrap(InputStream source) {
        Objects.requireNonNull(source, "source");
        if (bytesPerSecond == 0L) {
            return source;
        }
        return new FilterInputStream(source) {
            @Override
            public int read() throws IOException {
                int value = in.read();
                if (value >= 0) {
                    acquire(1);
                }
                return value;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                int read = in.read(buffer, offset, length);
                if (read > 0) {
                    acquire(read);
                }
                return read;
            }
        };
    }

    private void acquire(int bytes) throws InterruptedIOException {
        long availableAt = reserve(bytes);
        long waitNanos = Math.max(0L, availableAt - System.nanoTime());
        while (waitNanos > 0L) {
            LockSupport.parkNanos(waitNanos);
            if (Thread.interrupted()) {
                throw new InterruptedIOException("file delivery transfer interrupted");
            }
            waitNanos = Math.max(0L, availableAt - System.nanoTime());
        }
    }

    private synchronized long reserve(int bytes) {
        long now = System.nanoTime();
        long start = Math.max(now, nextAvailableNanos);
        long duration = Math.max(
            1L,
            Math.ceilDiv(Math.multiplyExact((long) bytes, NANOS_PER_SECOND), bytesPerSecond)
        );
        nextAvailableNanos = Math.addExact(start, duration);
        return start;
    }
}
