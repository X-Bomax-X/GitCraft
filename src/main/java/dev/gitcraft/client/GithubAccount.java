package dev.gitcraft.client;

import com.google.gson.*;
import com.sun.jna.Platform;
import com.sun.jna.platform.win32.Crypt32Util;
import dev.gitcraft.core.Disk;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import dev.gitcraft.core.WorldGit;

final class GithubAccount {
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private static JsonObject session;
    private static Path file(String name) { return GitCraft.root().getParent().resolve(name); }

    static String clientId() throws IOException {
        if (Files.isRegularFile(file("client-id.txt"))) return Files.readString(file("client-id.txt")).strip();
        try (var in = GithubAccount.class.getResourceAsStream("/gitcraft-client-id.txt")) {
            return in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        }
    }

    private static final class HttpError extends IOException {
        final int status;
        HttpError(int status) {
            super(status == 409 || status == 422 ? Ui.t("Состояние изменилось. Нажмите «Кто играет?» ещё раз.","State changed. Check the owner again.")
                    : Ui.t("GitHub вернул HTTP ","GitHub HTTP ") + status);
            this.status = status;
        }
    }

    private static JsonObject request(HttpRequest.Builder builder) throws IOException {
        var pending = HTTP.sendAsync(builder.timeout(Duration.ofSeconds(30)).header("Accept","application/json")
                .header("User-Agent","GitCraft").build(), HttpResponse.BodyHandlers.ofString());
        try {
            var response = pending.get(30, TimeUnit.SECONDS);
            if (response.statusCode() / 100 != 2) throw new HttpError(response.statusCode());
            return JsonParser.parseString(response.body()).getAsJsonObject();
        } catch (TimeoutException e) {
            pending.cancel(true);
            throw new IOException(Ui.t("GitHub не ответил за 30 секунд. Повторите запрос.","GitHub timed out after 30 seconds. Retry."), e);
        } catch (ExecutionException e) {
            throw new IOException(Ui.t("Ошибка соединения с GitHub: ","GitHub connection error: ") + e.getCause().getMessage(), e);
        } catch (InterruptedException e) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new IOException(Ui.t("Запрос прерван","Request interrupted"), e);
        }
    }

    private static JsonObject post(String endpoint, Map<String,String> params) throws IOException {
        var encoded = new StringJoiner("&");
        params.forEach((k,v) -> encoded.add(k + "=" + URLEncoder.encode(v, StandardCharsets.UTF_8)));
        return request(HttpRequest.newBuilder(URI.create("https://github.com/login/" + endpoint))
                .header("Content-Type","application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(encoded.toString())));
    }

    record Device(String id, String secret, String code, int interval, long deadline) {}
    static Device begin(String id) throws IOException {
        if (!id.matches("[A-Za-z0-9]{10,64}")) throw new IOException(Ui.t("Введите публичный Client ID из настроек GitHub App","Enter the public GitHub App Client ID"));
        var json = post("device/code", Map.of("client_id", id));
        if (!json.has("device_code")) throw new IOException(Ui.t("Проверьте Client ID и включите Device Flow в настройках GitHub App","Check the Client ID and enable Device Flow in your GitHub App"));
        return new Device(id,json.get("device_code").getAsString(),json.get("user_code").getAsString(),
                json.get("interval").getAsInt(),System.currentTimeMillis() + json.get("expires_in").getAsLong()*1000);
    }
    static JsonObject poll(Device device) throws IOException {
        return post("oauth/access_token",Map.of("client_id",device.id(),"device_code",device.secret(),
                "grant_type","urn:ietf:params:oauth:grant-type:device_code"));
    }

    static synchronized void accept(String id, JsonObject result) throws IOException {
        if (!result.has("access_token")) throw new IOException(Ui.t("GitHub не подтвердил вход","GitHub did not confirm sign-in"));
        result.addProperty("client_id",id);
        result.addProperty("expires",result.has("expires_in") ? System.currentTimeMillis()+1000L*result.get("expires_in").getAsLong() : Long.MAX_VALUE);
        Files.createDirectories(file("client-id.txt").getParent());
        Files.writeString(file("client-id.txt"),id);
        if (Platform.isWindows()) {
            var props = new Properties();
            byte[] encrypted = Crypt32Util.cryptProtectData(result.toString().getBytes(StandardCharsets.UTF_8));
            props.setProperty("session", Base64.getEncoder().encodeToString(encrypted));
            Disk.write(file("account.properties"),props);
        }
        session = result;
    }

    static synchronized boolean connected() { return session != null || Platform.isWindows() && Files.exists(file("account.properties")); }
    static synchronized void logout() throws IOException { Files.deleteIfExists(file("account.properties")); session = null; }
    static synchronized String token() throws IOException {
        if (session == null && connected()) {
            try {
                byte[] encrypted = Base64.getDecoder().decode(Disk.read(file("account.properties")).getProperty("session"));
                session = JsonParser.parseString(new String(Crypt32Util.cryptUnprotectData(encrypted),StandardCharsets.UTF_8)).getAsJsonObject();
            } catch (RuntimeException e) { throw new IOException(Ui.t("Подключите GitHub заново в меню GitCraft","Reconnect GitHub in GitCraft")); }
        }
        if (session == null) throw new IOException(Ui.t("Откройте GitCraft → Подключить GitHub","Open GitCraft → Connect GitHub"));
        if (session.get("expires").getAsLong() < System.currentTimeMillis()+60_000) {
            if (!session.has("refresh_token")) throw new IOException(Ui.t("Срок входа истёк. Подключите GitHub заново","Session expired. Reconnect GitHub"));
            String id = session.get("client_id").getAsString();
            accept(id, post("oauth/access_token",Map.of("client_id",id,"grant_type","refresh_token","refresh_token",session.get("refresh_token").getAsString())));
        }
        return session.get("access_token").getAsString();
    }

    private static List<JsonElement> pages(String endpoint, String key) throws IOException {
        var result = new ArrayList<JsonElement>();
        for (int page = 1; ; page++) {
            var uri = URI.create("https://api.github.com" + endpoint + "?per_page=100&page=" + page);
            var batch = request(HttpRequest.newBuilder(uri).header("Authorization","Bearer " + token()).GET()).getAsJsonArray(key);
            batch.forEach(result::add);
            if (batch.size() < 100) return result;
        }
    }

    private static String stateUrl(String remote) throws IOException {
        if (!remote.matches("https://github\\.com/[A-Za-z0-9-]+/[A-Za-z0-9_.-]+\\.git")) throw new IOException(Ui.t("Некорректный репозиторий","Invalid repository"));
        return "https://api.github.com/repos/" + remote.substring("https://github.com/".length(), remote.length()-4) + "/contents/state";
    }

    static WorldGit.Head worldState(String remote) throws IOException {
        return readState(stateUrl(remote), "Bearer " + token());
    }

    static WorldGit.Head readState(String stateEndpoint, String authorization) throws IOException {
        var url = stateEndpoint + "?ref=gitcraft-world-v1";
        JsonObject json;
        try {
            json = request(HttpRequest.newBuilder(URI.create(url)).header("Authorization",authorization).GET());
        } catch (HttpError e) {
            if (e.status != 404) throw e;
            String repoUrl = stateEndpoint.replaceFirst("/contents/state$", "");
            request(HttpRequest.newBuilder(URI.create(repoUrl)).header("Authorization",authorization).GET());
            try {
                request(HttpRequest.newBuilder(URI.create(repoUrl + "/git/ref/heads/gitcraft-world-v1"))
                        .header("Authorization",authorization).GET());
            } catch (HttpError missing) {
                if (missing.status == 404 || missing.status == 409) return new WorldGit.Head("", "", "", "", 0);
                throw missing;
            }
            throw new IOException(Ui.t("В ветке мира отсутствует файл state","Missing GitCraft state"));
        }
        Properties props = new Properties();
        props.load(new ByteArrayInputStream(Base64.getMimeDecoder().decode(json.get("content").getAsString())));
        if (!"1".equals(props.getProperty("format")) || !props.containsKey("owner") || !props.containsKey("nick"))
            throw new IOException(Ui.t("Некорректное состояние мира","Invalid world state"));
        return new WorldGit.Head(json.get("sha").getAsString(), props.getProperty("owner"),
                props.getProperty("nick"), props.getProperty("finished", ""), Long.parseLong(props.getProperty("expires", "0")),props);
    }

    static Void release(String remote, WorldGit.Head expected) throws IOException {
        writeRelease(stateUrl(remote), "Bearer " + token(), expected);
        return null;
    }

    static void writeRelease(String endpoint, String authorization, WorldGit.Head expected) throws IOException {
        if (!expected.busy()) throw new IOException(Ui.t("Мир уже свободен","Already released"));
        Properties free = new Properties();
        free.putAll(expected.info());
        free.remove("since");
        free.setProperty("expires","0");
        free.setProperty("format","1");
        free.setProperty("owner","");
        free.setProperty("nick","");
        free.setProperty("finished",expected.finished());
        var bytes = new ByteArrayOutputStream();
        free.store(bytes,"GitCraft");
        var body = new JsonObject();
        body.addProperty("sha",expected.sha());
        body.addProperty("branch","gitcraft-world-v1");
        body.addProperty("message","GitCraft: manual release");
        body.addProperty("content",Base64.getEncoder().encodeToString(bytes.toByteArray()));
        request(HttpRequest.newBuilder(URI.create(endpoint)).header("Authorization",authorization)
                .header("Content-Type","application/json").PUT(HttpRequest.BodyPublishers.ofString(body.toString())));
    }

    static List<String> repositories() throws IOException {
        var names = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for (var installation : pages("/user/installations","installations")) {
            long id = installation.getAsJsonObject().get("id").getAsLong();
            for (var item : pages("/user/installations/"+id+"/repositories","repositories")) {
                var repo = item.getAsJsonObject();
                if (!repo.get("archived").getAsBoolean() && (!repo.has("permissions") || repo.getAsJsonObject("permissions").get("push").getAsBoolean()))
                    names.add(repo.get("full_name").getAsString());
            }
        }
        return List.copyOf(names);
    }
}
