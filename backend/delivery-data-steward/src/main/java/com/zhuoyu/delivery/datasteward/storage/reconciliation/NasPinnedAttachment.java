package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Pinned, attachment-only transfer. A short/changed/replaced source never completes a declared-length download. */
public final class NasPinnedAttachment implements AutoCloseable {
    @FunctionalInterface interface Opener { InputStream open() throws IOException; }
    @FunctionalInterface interface Guard { void check() throws IOException; }
    private final long size;
    private final String checksum;
    private final Opener opener;
    private final Guard guard;
    private InputStream input;
    private boolean opened, closed;

    NasPinnedAttachment(long size, String checksum, Opener opener, Guard guard) {
        if (size<1 || (checksum!=null && !checksum.matches("[A-Fa-f0-9]{64}")))
            throw new IllegalArgumentException("Invalid frozen transfer evidence");
        this.size=size; this.checksum=checksum; this.opener=opener; this.guard=guard;
    }
    public void requireCurrent() throws IOException { guard.check(); }

    public synchronized InputStream open(Runnable requireAuthorizedRecord) throws IOException {
        if (opened || closed) throw new IOException("NAS_ATTACHMENT_CLOSED");
        opened=true;
        guard.check();
        var source=new PushbackInputStream(opener.open(),1);
        try {
            // Wait for the native helper actually to open/verify its descriptor before HTTP sends response headers.
            int first=source.read();
            if (first<0) throw new IOException("NAS_ATTACHMENT_CHANGED");
            source.unread(first);
            requireAuthorizedRecord.run();
            var hash=checksum==null ? null : MessageDigest.getInstance("SHA-256");
            input=new FilterInputStream(source) {
                private long remaining=size;
                private boolean complete;
                private long checkedAt=System.nanoTime();
                @Override public int read() throws IOException {
                    byte[] one=new byte[1];
                    return read(one,0,1)<0 ? -1 : one[0]&255;
                }
                @Override public int read(byte[] bytes,int offset,int length) throws IOException {
                    java.util.Objects.checkFromIndexSize(offset,length,bytes.length);
                    if (length==0) return 0;
                    if (complete) return -1;
                    long now=System.nanoTime();
                    if (now-checkedAt >= java.util.concurrent.TimeUnit.SECONDS.toNanos(10)) {
                        guard.check();
                        requireAuthorizedRecord.run();
                        checkedAt=now;
                    }
                    int n=in.read(bytes,offset,(int)Math.min(length,remaining));
                    if (n<0) throw new IOException("NAS_ATTACHMENT_TRUNCATED");
                    if (n>0 && hash!=null) hash.update(bytes,offset,n);
                    remaining-=n;
                    if (remaining==0) {
                        // Force native post-read fstat and a clean helper exit before yielding the final buffer.
                        if (in.read()!=-1 || (hash!=null && !checksum.equalsIgnoreCase(HexFormat.of().formatHex(hash.digest()))))
                            throw new IOException("NAS_ATTACHMENT_CHANGED");
                        guard.check();
                        requireAuthorizedRecord.run();
                        complete=true;
                    }
                    return n;
                }
                @Override public long skip(long n) {return 0;}
                @Override public boolean markSupported(){return false;}
                @Override public void reset() throws IOException {throw new IOException("NAS_ATTACHMENT_REPLAY_NOT_ALLOWED");}
            };
            return input;
        } catch (java.security.NoSuchAlgorithmException failure) {
            try {source.close();} catch(IOException ex) {failure.addSuppressed(ex);}
            throw new IOException("NAS_ATTACHMENT_HASH_UNAVAILABLE",failure);
        } catch (IOException | RuntimeException | Error failure) {
            try {source.close();} catch(IOException ex) {failure.addSuppressed(ex);}
            throw failure;
        }
    }
    @Override public synchronized void close() throws IOException {
        if (!closed) {closed=true; if(input!=null) input.close();}
    }
}
