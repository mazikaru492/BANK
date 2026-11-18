package com.example.bank;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.UUID;

/** Offline formatting only. Refuses to initialize a missing file or bypass the server lock. */
public final class ReadableJson {
    static Path format(Path directory) throws IOException {
        Path file=directory.resolve("state.json");
        if(!Files.isRegularFile(file)) throw new IOException("Existing state.json was not found; no data was created");
        try(BankStore store=new BankStore(directory)) {
            new BankService(store,Clock.systemUTC());
            Path backup=directory.resolve("state.backup-"+UUID.randomUUID()+".json");
            Files.copy(file,backup);
            store.transact(root->null);
            return backup;
        }
    }
    public static void main(String[] args) throws IOException {
        if(args.length!=1) throw new IllegalArgumentException("Specify the existing bank data directory");
        Path backup=format(Path.of(args[0]).toAbsolutePath().normalize());
        System.out.println("JSON formatted successfully. Original backup: "+backup);
    }
}
