package com.tacticus.analytics;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tacticus.analytics.model.PlayerModels.PlayerApiResponse;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

public class TacticusApiDownloader {

    private static final String BASE_URL = "https://api.tacticusgame.com/api/v1";
    private static final int MAX_ERROR_BODY_LENGTH = 250;
    private static final HttpClient SHARED_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .build();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static class ApiRequestException extends IOException {
        private final int statusCode;

        public ApiRequestException(int statusCode, String message) {
            super(message);
            this.statusCode = statusCode;
        }

        public int statusCode() {
            return statusCode;
        }
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        boolean inDataDir = Files.exists(Path.of("heroes_index.json")) || Files.exists(Path.of("faction_heroes.json"));
        Path dataDir = inDataDir ? Path.of(".") : Path.of("data");
        if (!Files.exists(dataDir)) {
            Files.createDirectories(dataDir);
        }

        String apiKey = loadApiKey(dataDir);
        if (apiKey == null || apiKey.isBlank()) {
            System.out.println("ERROR: API key not found!");
            System.out.println(
                    "Please create 'api_key.txt' in the project root or inside 'data' folder and paste your key into it.");
            return;
        }

        System.out.println("Starting data download from Tacticus API...");

        fetchAndSave(SHARED_CLIENT, apiKey, "/player", dataDir.resolve("my_player_data.json"));
        fetchAndSave(SHARED_CLIENT, apiKey, "/guild", dataDir.resolve("my_guild_data.json"));
        fetchAndSave(SHARED_CLIENT, apiKey, "/guildRaid", dataDir.resolve("my_guild_raid_data.json"));

        System.out.println("Finished! Check the '" + dataDir.toAbsolutePath() + "' folder.");
    }

    public static PlayerApiResponse fetchPlayerData(String apiKey) throws IOException, InterruptedException {
        String json = fetchEndpoint(SHARED_CLIENT, apiKey, "/player");
        try {
            PlayerApiResponse parsed = MAPPER.readValue(json, PlayerApiResponse.class);
            if (parsed == null || parsed.player() == null) {
                throw new ApiRequestException(502, "Empty or invalid player payload returned by Tacticus API.");
            }
            return parsed;
        } catch (JsonProcessingException e) {
            throw new ApiRequestException(502, "Malformed JSON returned by Tacticus API: " + e.getOriginalMessage());
        }
    }

    public static String fetchEndpoint(HttpClient client, String apiKey, String endpoint)
            throws IOException, InterruptedException {
        if (apiKey == null || apiKey.isBlank()) {
            throw new ApiRequestException(401, "API key is empty.");
        }

        String url = BASE_URL + endpoint;
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("Accept", "application/json")
                .header("X-API-KEY", apiKey.trim())
                .GET()
                .build();

        HttpResponse<String> response = client.send(request,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        int status = response.statusCode();

        if (status == 200) {
            return response.body();
        }
        if (status == 401 || status == 403) {
            throw new ApiRequestException(status,
                    "API key rejected or missing required scope (HTTP " + status + ").");
        }
        throw new ApiRequestException(status,
                "Tacticus API error (HTTP " + status + "): " + truncateBody(response.body()));
    }

    private static void fetchAndSave(
            HttpClient client,
            String apiKey,
            String endpoint,
            Path outputFile) throws IOException, InterruptedException {
        System.out.println("Requesting: " + BASE_URL + endpoint + " ...");
        try {
            String body = fetchEndpoint(client, apiKey, endpoint);
            DefaultPrettyPrinter printer = new DefaultPrettyPrinter();
            printer.indentArraysWith(DefaultIndenter.SYSTEM_LINEFEED_INSTANCE);
            String prettyJson = MAPPER.writer(printer).writeValueAsString(MAPPER.readTree(body));
            Files.writeString(outputFile, prettyJson, StandardCharsets.UTF_8);
            System.out.println("SUCCESS [200]: Saved to " + outputFile.toAbsolutePath());
        } catch (ApiRequestException e) {
            if (e.statusCode() == 401 || e.statusCode() == 403) {
                System.out.println("SKIPPED [" + e.statusCode() + "] for " + endpoint
                        + ": Key does not have permission/scope for this endpoint.");
            } else {
                System.out.println("FAILED [" + e.statusCode() + "] for " + endpoint + ": " + e.getMessage());
            }
        } catch (JsonProcessingException e) {
            System.out.println("FAILED [INVALID_JSON] for " + endpoint + ": " + e.getOriginalMessage());
        }
    }

    private static String truncateBody(String body) {
        if (body == null || body.isBlank()) {
            return "<empty response>";
        }
        String singleLine = body.replaceAll("\\s+", " ").trim();
        if (singleLine.length() <= MAX_ERROR_BODY_LENGTH) {
            return singleLine;
        }
        return singleLine.substring(0, MAX_ERROR_BODY_LENGTH) + "...";
    }

    private static String loadApiKey(Path dataDir) throws IOException {
        Path rootKeyFile = Path.of("api_key.txt");
        if (Files.exists(rootKeyFile)) {
            return Files.readString(rootKeyFile, StandardCharsets.UTF_8).trim();
        }
        Path dataKeyFile = dataDir.resolve("api_key.txt");
        if (Files.exists(dataKeyFile)) {
            return Files.readString(dataKeyFile, StandardCharsets.UTF_8).trim();
        }
        return System.getenv("TACTICUS_API_KEY");
    }
}