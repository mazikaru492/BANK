package com.example.bank;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/** One JSON object per line; never accepts request bodies, cookies or credentials. */
final class AuditLog {
    private final Path directory;
    private final Clock clock;
    AuditLog(Path directory, Clock clock) throws IOException {
        this.directory=directory.toAbsolutePath(); this.clock=clock;
        Files.createDirectories(this.directory);
    }
    Path directory() { return directory; }
    synchronized void write(String event, Map<String,Object> fields) {
        ZonedDateTime now=clock.instant().atZone(ZoneId.of("Asia/Tokyo"));
        Map<String,Object> record=new LinkedHashMap<>();
        record.put("time",now.toOffsetDateTime().toString());
        record.put("event",event); record.putAll(fields);
        String line=Json.stringify(record);
        System.out.println(line);
        try {
            Files.writeString(directory.resolve("bank-"+now.toLocalDate()+".log"),line+System.lineSeparator(),
                StandardCharsets.UTF_8,StandardOpenOption.CREATE,StandardOpenOption.APPEND);
        } catch(IOException e) {
            // A committed money transfer must not be reported as failed because logging failed.
            System.err.println("BANK LOG WRITE FAILED: check disk space and log directory permissions.");
        }
    }
}
