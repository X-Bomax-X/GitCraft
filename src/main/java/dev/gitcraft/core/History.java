package dev.gitcraft.core;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.revwalk.RevWalk;

/** Read commit headers only. A selected version is fetched separately at depth one. */
public record History(String head, List<Version> entries, boolean more) {
    public record Version(String sha, long date, String author, long seconds, long size) {
        public String label() {
            return time(date)+"  "+author+"  "+(seconds<0 ? sha.substring(0,7) : duration(seconds)+" · "+mib(size));
        }
    }

    public static String time(long millis) {
        return millis==0 ? "—" : DateTimeFormatter.ofPattern("dd.MM.yy HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(millis));
    }
    public static String duration(long seconds) { return "%d:%02d:%02d".formatted(seconds/3600,seconds/60%60,seconds%60); }
    public static String mib(long bytes) { return String.format(Locale.ROOT,"%.1f MiB",bytes/1048576d); }

    private static Version parse(String id,long time,String message) {
        if (!id.matches("[0-9a-f]{40}")) throw new IllegalArgumentException("Invalid commit");
        String[] parts = message.strip().split(" [|] ");
        if (parts.length==4 && parts[0].equals("GitCraft save")) {
            try { return new Version(id,time,parts[1],Long.parseLong(parts[2]),Long.parseLong(parts[3])); }
            catch (NumberFormatException ignored) {}
        }
        // Older versions used identical messages for snapshots and heartbeats.
        return message.startsWith("GitCraft: lock") || message.startsWith("GitCraft: manual release")
                ? null : new Version(id,time,"legacy",-1,0);
    }

    public static History list(String origin, int page, String anchor) throws IOException {
        if (page<1 || anchor!=null && !anchor.matches("[0-9a-f]{40}")) throw new IOException("Invalid history cursor");
        var entries = new ArrayList<Version>();
        String head = anchor;
        int count=0;
        if (origin.matches("https://github[.]com/[A-Za-z0-9-]+/[A-Za-z0-9_.-]+[.]git")) {
            String repo = origin.substring("https://github.com/".length(),origin.length()-4);
            var request = HttpRequest.newBuilder(URI.create("https://api.github.com/repos/"+repo+"/commits?sha="
                    +(anchor==null ? "gitcraft-world-v1" : anchor)+"&per_page=100&page="+page))
                    .header("Authorization","Bearer "+WorldGit.login.token()).header("User-Agent","GitCraft/1.0")
                    .timeout(Duration.ofSeconds(30)).build();
            var future = HttpClient.newHttpClient().sendAsync(request,HttpResponse.BodyHandlers.ofString());
            try {
                var response = future.get(30,TimeUnit.SECONDS);
                if (response.statusCode()!=200) throw new IOException("GitHub HTTP "+response.statusCode());
                for (var item : JsonParser.parseString(response.body()).getAsJsonArray()) {
                    String id = item.getAsJsonObject().get("sha").getAsString();
                    if (head==null) head=id;
                    var commit = item.getAsJsonObject().getAsJsonObject("commit");
                    long time = Instant.parse(commit.getAsJsonObject("committer").get("date").getAsString()).toEpochMilli();
                    var version = parse(id,time,commit.get("message").getAsString());
                    if (version!=null) entries.add(version);
                    count++;
                }
            } catch (Exception e) {
                future.cancel(true);
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                throw new IOException("GitHub: "+e.getMessage(),e);
            }
        } else {
            if (origin.contains("://") || !java.nio.file.Path.of(origin).isAbsolute()) throw new IOException("Invalid repository");
            try (var git=Git.open(new java.io.File(origin)); var walk=new RevWalk(git.getRepository())) {
                var tip=git.getRepository().resolve(anchor==null ? WorldGit.BRANCH : anchor);
                if (tip==null) throw new IOException("No world");
                head=tip.name();
                walk.markStart(walk.parseCommit(tip));
                int skip=(page-1)*100;
                for (var commit:walk) {
                    if (skip-->0) continue;
                    var version=parse(commit.name(),commit.getCommitTime()*1000L,commit.getFullMessage());
                    if (version!=null) entries.add(version);
                    if (++count==100) break;
                }
            }
        }
        return new History(head,List.copyOf(entries),count==100);
    }
}
