package com.example.bank;

import java.io.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Function;

/** Single-process durable store. State is published only after atomic file replacement. */
final class BankStore implements AutoCloseable {
    private static final long MAX_BYTES=256L*1024*1024;
    private final Path directory;
    private final Path stateFile;
    private final FileChannel lockChannel;
    private final FileLock lock;
    private Map<String,Object> state;
    private boolean closed;

    BankStore(Path directory) throws IOException {
        this.directory=directory.toAbsolutePath().normalize();
        Files.createDirectories(this.directory);
        stateFile=this.directory.resolve("state.json");
        lockChannel=FileChannel.open(this.directory.resolve("state.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
        FileLock acquired=null;
        try {
            try { acquired=lockChannel.tryLock(); }
            catch(OverlappingFileLockException ex) { throw new IOException("Data directory is already locked",ex); }
            if(acquired==null) throw new IOException("Data directory is already locked");
            if(Files.exists(stateFile)) {
                if(Files.size(stateFile)>MAX_BYTES) throw new IOException("State file exceeds size limit");
                String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(Files.readAllBytes(stateFile))).toString();
                state=Json.object(Json.parse(text)); validate(state);
            } else { state=initial(); persist(state); }
        } catch(IOException | RuntimeException ex) {
            if(acquired!=null) acquired.release(); lockChannel.close();
            if(ex instanceof IOException io) throw io;
            throw new IOException("Invalid persisted bank state",ex);
        }
        lock=acquired;
    }

    synchronized <T> T transact(Function<Map<String,Object>,T> operation) {
        ensureOpen(); Map<String,Object> working=copy(state);
        T result=operation.apply(working);
        validate(working);
        Map<String,Object> committed=copy(working);
        T detached=detach(result);
        try { persist(committed); } catch(IOException ex) { throw new UncheckedIOException("Unable to persist bank state",ex); }
        state=committed;
        return detached;
    }

    synchronized <T> T read(Function<Map<String,Object>,T> operation) { ensureOpen(); return operation.apply(copy(state)); }

    @Override public synchronized void close() throws IOException {
        if(closed) return;
        closed=true;
        try { lock.release(); } finally { lockChannel.close(); }
    }

    private void ensureOpen() { if(closed) throw new IllegalStateException("Bank store is closed"); }
    private static Map<String,Object> initial() {
        Map<String,Object> root=new LinkedHashMap<>(); root.put("version",1L); root.put("accounts",new LinkedHashMap<String,Object>()); root.put("sessions",new LinkedHashMap<String,Object>()); root.put("market",null);
        Map<String,Object> legacy=new LinkedHashMap<>(); legacy.put("price",1000L); legacy.put("prices",new ArrayList<>(List.of(1000L))); legacy.put("updatedAt",0L); root.put("legacyMarket",legacy);
        return root;
    }
    private static void validate(Map<String,Object> root) {
        if(!Long.valueOf(1).equals(root.get("version"))) throw new IllegalArgumentException("Unsupported state version");
        if(!root.keySet().equals(Set.of("version","accounts","sessions","market","legacyMarket"))) throw new IllegalArgumentException("Invalid root structure");
        Json.object(root.get("accounts")); Json.object(root.get("sessions"));
        for(Object account : Json.object(root.get("accounts")).values()) Json.object(account);
        for(Object session : Json.object(root.get("sessions")).values()) Json.object(session);
        if(root.get("market")!=null) Json.object(root.get("market"));
        Map<String,Object> legacy=Json.object(root.get("legacyMarket"));
        if(!(legacy.get("price") instanceof Number) || !(legacy.get("updatedAt") instanceof Number)) throw new IllegalArgumentException("Invalid legacy market");
        List<Object> prices=Json.array(legacy.get("prices"));
        if(prices.isEmpty()) throw new IllegalArgumentException("Missing legacy prices");
        for(Object price:prices) if(!(price instanceof Number)) throw new IllegalArgumentException("Invalid legacy price");
    }
    private static Map<String,Object> copy(Map<String,Object> value) { return Json.object(Json.parse(Json.stringify(value))); }
    @SuppressWarnings("unchecked") private static <T> T detach(T value) {
        if(value instanceof Map<?,?> || value instanceof List<?>) return (T)Json.parse(Json.stringify(value));
        return value;
    }
    private void persist(Map<String,Object> value) throws IOException {
        byte[] bytes=(Json.stringifyPretty(value)+"\n").getBytes(StandardCharsets.UTF_8);
        if(bytes.length>MAX_BYTES) throw new IOException("State file exceeds size limit");
        Path temporary=Files.createTempFile(directory,"state-",".tmp");
        try {
            try(FileChannel out=FileChannel.open(temporary,StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer=ByteBuffer.wrap(bytes); while(buffer.hasRemaining()) out.write(buffer); out.force(true);
            }
            Files.move(temporary,stateFile,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }
}
