package com.tacticus.analytics.common;

import java.nio.file.Files;
import java.nio.file.Path;

public record DataPaths(
        Path dataDir,
        Path gameDataDir,
        Path heroesDir,
        Path abilitiesDir,
        Path guildRaidDir) {

    public static DataPaths resolve() {
        Path dataDir = (Files.exists(Path.of("heroes_index.json")) || Files.isDirectory(Path.of("heroes")))
                ? Path.of(".")
                : Path.of("data");
        Path gameDataDir = Files.isDirectory(dataDir.resolve("game-data"))
                ? dataDir.resolve("game-data")
                : dataDir;
        Path heroesDir = Files.isDirectory(dataDir.resolve("heroes"))
                ? dataDir.resolve("heroes")
                : gameDataDir.resolve("heroes");
        Path abilitiesDir = Files.isDirectory(gameDataDir.resolve("abilities"))
                ? gameDataDir.resolve("abilities")
                : dataDir.resolve("abilities");
        Path guildRaidDir = Files.isDirectory(dataDir.resolve("guild-raid"))
                ? dataDir.resolve("guild-raid")
                : gameDataDir.resolve("guild-raid");
        return new DataPaths(dataDir, gameDataDir, heroesDir, abilitiesDir, guildRaidDir);
    }

    public Path resolveDataFile(String fileName) {
        Path direct = dataDir.resolve(fileName);
        if (Files.exists(direct)) {
            return direct;
        }
        return gameDataDir.resolve(fileName);
    }

    public Path heroesIndexFile() {
        return resolveDataFile("heroes_index.json");
    }

    public Path traitsYamlFile() {
        return resolveDataFile("traits.yaml");
    }

    public Path traitValuesFile() {
        return resolveDataFile("trait_description_values.generated.json");
    }

    public Path abilitiesDisplayFile() {
        return resolveDataFile("abilities_display.json");
    }

    public Path npcsFile() {
        return resolveDataFile("npcs.json");
    }

    public Path itemsFile() {
        return resolveDataFile("items.json");
    }
}