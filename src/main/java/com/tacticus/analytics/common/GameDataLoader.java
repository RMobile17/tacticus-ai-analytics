package com.tacticus.analytics.common;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.tacticus.analytics.model.GameModels.AbilityData;
import com.tacticus.analytics.model.GameModels.AbilityDisplayMetadata;
import com.tacticus.analytics.model.GameModels.DetailedHeroFile;
import com.tacticus.analytics.model.GameModels.FactionHeroRef;
import com.tacticus.analytics.model.GameModels.HeroAbilitiesEntry;
import com.tacticus.analytics.model.GameModels.HeroIndexEntry;
import com.tacticus.analytics.model.GameModels.ItemDefinition;
import com.tacticus.analytics.model.GameModels.NpcEntry;
import com.tacticus.analytics.model.GameModels.TraitHeroRef;
import com.tacticus.analytics.model.GameModels.TraitMetadata;
import com.tacticus.analytics.model.GameModels.TraitValueEntry;
import com.tacticus.analytics.model.GameModels.TraitValuesFile;
import com.tacticus.analytics.model.GameModels.TraitYamlEntry;
import com.tacticus.analytics.model.GameModels.TraitsYamlFile;
import com.tacticus.analytics.model.HeroProfile;
import com.tacticus.analytics.model.PlayerModels.PlayerAbility;
import com.tacticus.analytics.model.PlayerModels.PlayerApiResponse;
import com.tacticus.analytics.model.PlayerModels.PlayerDetails;
import com.tacticus.analytics.model.PlayerModels.PlayerUnit;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class GameDataLoader {

    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();
    private static final ObjectMapper YAML_MAPPER = new ObjectMapper(new YAMLFactory());
    private static final Pattern TAG_PATTERN = Pattern.compile("<[^>]+>");
    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\{\\[(.+?)\\]\\}");

    private GameDataLoader() {
    }

    public record StaticGameCatalog(
            Map<String, HeroProfile> baseHeroesById,
            Map<String, List<FactionHeroRef>> factionHeroes,
            Map<String, List<TraitHeroRef>> traitHeroes,
            Map<String, TraitMetadata> traitLookup,
            Map<String, AbilityDisplayMetadata> abilityDisplayLookup,
            Map<String, ItemDefinition> itemsCatalog,
            Map<String, AbilityData> abilitiesCatalog,
            Map<String, String> mowSecondaryLookup,
            Path abilitiesDir) {
    }

    public record LoadedGameData(
            Map<String, HeroProfile> heroesById,
            Map<String, List<FactionHeroRef>> factionHeroes,
            Map<String, List<TraitHeroRef>> traitHeroes,
            Map<String, TraitMetadata> traitLookup,
            Map<String, AbilityDisplayMetadata> abilityDisplayLookup,
            Map<String, ItemDefinition> itemsCatalog,
            PlayerDetails playerDetails,
            int matchedPlayerUnits) {
    }

    public static Map<String, TraitMetadata> loadTraitLookup(DataPaths paths) throws IOException {
        Map<String, Map<String, TraitValueEntry>> traitValuesById = new HashMap<>();
        Path valuesPath = paths.traitValuesFile();
        if (Files.exists(valuesPath)) {
            TraitValuesFile valuesFile = JSON_MAPPER.readValue(valuesPath.toFile(), TraitValuesFile.class);
            if (valuesFile != null && valuesFile.traits() != null) {
                valuesFile.traits().forEach((traitKey, vars) -> {
                    if (traitKey != null && vars != null) {
                        traitValuesById.put(traitKey.toLowerCase(), vars);
                    }
                });
            }
        }

        Map<String, TraitMetadata> traitLookup = new HashMap<>();
        Path yamlPath = paths.traitsYamlFile();
        if (Files.exists(yamlPath)) {
            System.out.println("Loading trait metadata from: " + yamlPath.toAbsolutePath());
            TraitsYamlFile yamlFile = YAML_MAPPER.readValue(yamlPath.toFile(), TraitsYamlFile.class);
            if (yamlFile != null && yamlFile.traits() != null) {
                for (TraitYamlEntry entry : yamlFile.traits()) {
                    String id = (entry.id() != null && !entry.id().isBlank()) ? entry.id() : entry.gameId();
                    if (id == null || id.isBlank()) {
                        continue;
                    }
                    String label = resolveTraitLabel(entry, id);
                    String desc = resolveTraitDescription(entry, traitValuesById);
                    TraitMetadata meta = new TraitMetadata(id, label, desc, List.of());

                    traitLookup.put(id.toLowerCase(), meta);
                    if (entry.gameId() != null && !entry.gameId().isBlank()) {
                        traitLookup.putIfAbsent(entry.gameId().toLowerCase(), meta);
                    }
                }
            }
        }
        return traitLookup;
    }

    public static Map<String, AbilityDisplayMetadata> loadAbilityDisplayLookup(DataPaths paths) throws IOException {
        Map<String, AbilityDisplayMetadata> lookup = new HashMap<>();
        Path displayPath = paths.abilitiesDisplayFile();
        if (Files.exists(displayPath)) {
            System.out.println("Loading ability display metadata from: " + displayPath.toAbsolutePath());
            Map<String, AbilityDisplayMetadata> rawMap = JSON_MAPPER.readValue(
                    displayPath.toFile(),
                    new TypeReference<>() {
                    });
            rawMap.forEach((key, meta) -> {
                if (key != null && meta != null) {
                    lookup.put(key.toLowerCase(), meta);
                    if (meta.gameId() != null && !meta.gameId().isBlank()) {
                        lookup.putIfAbsent(meta.gameId().toLowerCase(), meta);
                    }
                }
            });
        }
        return lookup;
    }

    public static StaticGameCatalog loadStaticCatalog(DataPaths paths) throws IOException {
        Map<String, TraitMetadata> traitLookup = loadTraitLookup(paths);
        Map<String, AbilityDisplayMetadata> abilityDisplayLookup = loadAbilityDisplayLookup(paths);

        File itemsFile = paths.itemsFile().toFile();
        final Map<String, ItemDefinition> itemsCatalog;
        if (itemsFile.exists()) {
            System.out.println("Loading items catalog from: " + itemsFile.toPath().toAbsolutePath());
            itemsCatalog = JSON_MAPPER.readValue(itemsFile, new TypeReference<>() {
            });
        } else {
            itemsCatalog = Map.of();
        }

        Map<String, HeroProfile> baseHeroesById = new TreeMap<>();
        Map<String, String> rawFactionByHeroId = new HashMap<>();

        Path heroesIndexPath = paths.heroesIndexFile();
        if (Files.exists(heroesIndexPath)) {
            System.out.println("Loading heroes index from: " + heroesIndexPath.toAbsolutePath());
            Map<String, HeroIndexEntry> indexMap = JSON_MAPPER.readValue(
                    heroesIndexPath.toFile(),
                    new TypeReference<>() {
                    });
            indexMap.forEach((key, ref) -> {
                String id = (ref.id() != null && !ref.id().isBlank()) ? ref.id() : key;
                HeroProfile profile = baseHeroesById.computeIfAbsent(id, k -> new HeroProfile());
                profile.id = id;
                profile.name = ref.name();
                profile.faction = GameTextFormatter.formatFactionName(ref.factionId());
                profile.rarity = ref.baseRarity();
                if (ref.factionId() != null && !ref.factionId().isBlank()) {
                    rawFactionByHeroId.put(id, ref.factionId());
                }
            });
        }

        if (Files.exists(paths.heroesDir()) && Files.isDirectory(paths.heroesDir())) {
            System.out.println("Loading detailed hero files from: " + paths.heroesDir().toAbsolutePath());
            try (Stream<Path> fileStream = Files.list(paths.heroesDir())) {
                List<Path> jsonFiles = fileStream.filter(p -> p.toString().endsWith(".json")).sorted().toList();
                for (Path heroFile : jsonFiles) {
                    DetailedHeroFile dHero = JSON_MAPPER.readValue(heroFile.toFile(), DetailedHeroFile.class);
                    if (dHero == null || dHero.id() == null || dHero.id().isBlank()) {
                        continue;
                    }
                    HeroProfile profile = baseHeroesById.computeIfAbsent(dHero.id(), k -> new HeroProfile());
                    profile.id = dHero.id();
                    if (profile.name == null || profile.name.isBlank()) {
                        profile.name = (dHero.name() != null && !dHero.name().isBlank()) ? dHero.name()
                                : dHero.longName();
                    }
                    if (dHero.factionId() != null && !dHero.factionId().isBlank()) {
                        rawFactionByHeroId.put(dHero.id(), dHero.factionId());
                        if (profile.faction == null || profile.faction.isBlank() || "Unknown".equals(profile.faction)) {
                            profile.faction = GameTextFormatter.formatFactionName(dHero.factionId());
                        }
                    }
                    if ((profile.rarity == null || profile.rarity.isBlank()) && dHero.baseRarity() != null) {
                        profile.rarity = dHero.baseRarity();
                    }
                    profile.details = dHero;

                    if (dHero.traits() != null) {
                        Set<String> seenTraits = new LinkedHashSet<>();
                        for (String traitKey : dHero.traits()) {
                            if (traitKey == null || traitKey.isBlank()) {
                                continue;
                            }
                            if (seenTraits.add(traitKey.toLowerCase())) {
                                TraitMetadata meta = traitLookup.getOrDefault(
                                        traitKey.toLowerCase(),
                                        new TraitMetadata(traitKey, formatFallbackName(traitKey), "", List.of()));
                                profile.traits.add(meta);
                            }
                        }
                    }
                }
            }
        }

        Map<String, List<FactionHeroRef>> factionHeroes = new TreeMap<>();
        Map<String, List<TraitHeroRef>> traitHeroes = new TreeMap<>();
        Map<String, Set<String>> traitSeenHeroIds = new HashMap<>();

        for (HeroProfile profile : baseHeroesById.values()) {
            String factionKey = rawFactionByHeroId.getOrDefault(
                    profile.id,
                    profile.details != null && profile.details.factionId() != null
                            ? profile.details.factionId()
                            : "Unknown");
            String heroName = profile.name != null ? profile.name : profile.id;
            String heroRarity = profile.rarity != null ? profile.rarity : "Unknown";

            factionHeroes.computeIfAbsent(factionKey, k -> new ArrayList<>())
                    .add(new FactionHeroRef(profile.id, heroName, heroRarity));

            for (TraitMetadata trait : profile.traits) {
                String traitKey = trait.id() != null ? trait.id() : trait.displayName("Unknown");
                Set<String> seen = traitSeenHeroIds.computeIfAbsent(traitKey, k -> new LinkedHashSet<>());
                if (seen.add(profile.id)) {
                    traitHeroes.computeIfAbsent(traitKey, k -> new ArrayList<>())
                            .add(new TraitHeroRef(profile.id, heroName));
                }
            }
        }

        factionHeroes.values()
                .forEach(list -> list.sort(Comparator.comparing(FactionHeroRef::name, String.CASE_INSENSITIVE_ORDER)));
        traitHeroes.values()
                .forEach(list -> list.sort(Comparator.comparing(TraitHeroRef::name, String.CASE_INSENSITIVE_ORDER)));

        Map<String, AbilityData> abilitiesCatalog = loadAbilitiesCatalog(paths.abilitiesDir(), JSON_MAPPER);
        Map<String, String> mowSecondaryLookup = loadMowSecondaryLookup(paths.npcsFile());

        return new StaticGameCatalog(
                baseHeroesById,
                factionHeroes,
                traitHeroes,
                traitLookup,
                abilityDisplayLookup,
                itemsCatalog,
                abilitiesCatalog,
                mowSecondaryLookup,
                paths.abilitiesDir());
    }

    public static LoadedGameData bindPlayerData(StaticGameCatalog catalog, PlayerApiResponse playerResponse) {
        Map<String, HeroProfile> heroesById = new TreeMap<>();
        for (Map.Entry<String, HeroProfile> entry : catalog.baseHeroesById().entrySet()) {
            heroesById.put(entry.getKey(), copyHeroProfile(entry.getValue()));
        }

        PlayerDetails playerDetails = null;
        int matchedPlayerUnits = 0;
        if (playerResponse != null && playerResponse.player() != null) {
            playerDetails = playerResponse.player().details();
            List<PlayerUnit> pUnits = playerResponse.player().units();
            if (pUnits != null) {
                for (PlayerUnit pu : pUnits) {
                    HeroProfile matched = ProgressionHelper.findMatchingHeroProfile(pu, heroesById.values());
                    if (matched != null) {
                        matched.playerUnit = pu;
                        matchedPlayerUnits++;
                    } else {
                        System.out.println(
                                "Warning: Could not match player unit '" + pu.name() + "' (ID: " + pu.id() + ")");
                    }
                }
            }
        }

        Map<String, AbilityData> abilityFileCache = new HashMap<>();
        for (HeroProfile profile : heroesById.values()) {
            profile.abilities = enrichAbilities(
                    profile,
                    catalog.abilitiesCatalog(),
                    catalog.abilityDisplayLookup(),
                    catalog.mowSecondaryLookup(),
                    catalog.abilitiesDir(),
                    JSON_MAPPER,
                    abilityFileCache);
        }

        return new LoadedGameData(
                heroesById,
                catalog.factionHeroes(),
                catalog.traitHeroes(),
                catalog.traitLookup(),
                catalog.abilityDisplayLookup(),
                catalog.itemsCatalog(),
                playerDetails,
                matchedPlayerUnits);
    }

    public static LoadedGameData loadAll(DataPaths paths) throws IOException {
        StaticGameCatalog catalog = loadStaticCatalog(paths);
        PlayerApiResponse playerResponse = null;
        File playerFile = paths.dataDir().resolve("my_player_data.json").toFile();
        if (playerFile.exists()) {
            System.out.println("Loading personal player data from my_player_data.json...");
            playerResponse = JSON_MAPPER.readValue(playerFile, PlayerApiResponse.class);
        }
        LoadedGameData loaded = bindPlayerData(catalog, playerResponse);
        if (playerFile.exists()) {
            System.out.println("Matched " + loaded.matchedPlayerUnits() + " unlocked player units!");
        }
        return loaded;
    }

    private static String resolveTraitLabel(TraitYamlEntry entry, String fallbackId) {
        if (entry.simpleName() != null && !entry.simpleName().isBlank()) {
            return entry.simpleName().trim();
        }
        if (entry.name() != null && !entry.name().isBlank()) {
            String stripped = TAG_PATTERN.matcher(entry.name()).replaceAll("").trim();
            if (!stripped.isEmpty()) {
                return stripped;
            }
        }
        return formatFallbackName(fallbackId);
    }

    private static String resolveTraitDescription(
            TraitYamlEntry entry,
            Map<String, Map<String, TraitValueEntry>> traitValuesById) {
        if (entry.description() == null || entry.description().isBlank()) {
            return "";
        }

        Map<String, String> resolvedVars = new HashMap<>();
        if (entry.variables() != null) {
            entry.variables().forEach((k, v) -> {
                if (k != null && v != null) {
                    resolvedVars.put(k.toLowerCase(), String.valueOf(v));
                }
            });
        }

        Map<String, TraitValueEntry> generatedVars = null;
        if (entry.id() != null) {
            generatedVars = traitValuesById.get(entry.id().toLowerCase());
        }
        if (generatedVars == null && entry.gameId() != null) {
            generatedVars = traitValuesById.get(entry.gameId().toLowerCase());
        }
        if (generatedVars != null) {
            generatedVars.forEach((k, v) -> {
                if (k != null && v != null && v.value() != null) {
                    resolvedVars.put(k.toLowerCase(), String.valueOf(v.value()));
                }
            });
        }

        String cleaned = TAG_PATTERN.matcher(entry.description()).replaceAll("");
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(cleaned);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String key = matcher.group(1).trim();
            String val = resolvedVars.get(key.toLowerCase());
            String replacement = val != null ? val : matcher.group(0);
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);

        return sb.toString()
                .replace("+-", "-")
                .replace("--", "-")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static Map<String, String> loadMowSecondaryLookup(Path npcsFile) {
        Map<String, String> lookup = new HashMap<>();
        if (!Files.exists(npcsFile)) {
            return lookup;
        }
        try {
            Map<String, NpcEntry> npcs = JSON_MAPPER.readValue(
                    npcsFile.toFile(),
                    new TypeReference<>() {
                    });
            for (NpcEntry npc : npcs.values()) {
                if (npc == null || npc.traits() == null || npc.activeAbilities() == null) {
                    continue;
                }
                boolean isMoW = npc.traits().stream().anyMatch(t -> "MachineOfWar".equalsIgnoreCase(t));
                if (!isMoW || npc.activeAbilities().size() < 2) {
                    continue;
                }
                String primary = npc.activeAbilities().get(0);
                String secondary = npc.activeAbilities().get(1);
                if (secondary == null || secondary.isBlank()) {
                    continue;
                }
                if (primary != null && !primary.isBlank()) {
                    lookup.putIfAbsent("ability:" + primary.toLowerCase(), secondary);
                }
                if (npc.factionId() != null && npc.name() != null) {
                    lookup.putIfAbsent("unit:" + npc.factionId().toLowerCase() + "|" + normalizeKey(npc.name()),
                            secondary);
                }
            }
        } catch (IOException e) {
            System.out.println("Warning: Failed to read npcs.json for MoW secondary abilities: " + e.getMessage());
        }
        return lookup;
    }

    private static HeroProfile copyHeroProfile(HeroProfile source) {
        HeroProfile copy = new HeroProfile();
        copy.id = source.id;
        copy.name = source.name;
        copy.faction = source.faction;
        copy.rarity = source.rarity;
        copy.traits = new ArrayList<>(source.traits);
        copy.abilities = source.abilities;
        copy.details = source.details;
        copy.playerUnit = null;
        return copy;
    }

    private static Map<String, AbilityData> loadAbilitiesCatalog(Path abilitiesDir, ObjectMapper mapper) {
        Map<String, AbilityData> catalog = new HashMap<>();
        if (!Files.isDirectory(abilitiesDir)) {
            return catalog;
        }

        List<String> bucketFiles = List.of("active.json", "passive.json", "other.json");
        for (String fileName : bucketFiles) {
            Path file = abilitiesDir.resolve(fileName);
            if (!Files.exists(file)) {
                continue;
            }
            try {
                Map<String, AbilityData> rawMap = mapper.readValue(
                        file.toFile(),
                        new TypeReference<>() {
                        });
                rawMap.forEach((key, data) -> {
                    if (key != null && data != null) {
                        catalog.put(key.toLowerCase(), data);
                        if (data.gameId() != null && !data.gameId().isBlank()) {
                            catalog.putIfAbsent(data.gameId().toLowerCase(), data);
                        }
                    }
                });
            } catch (IOException e) {
                System.out.println("Warning: Failed to parse abilities file " + file + ": " + e.getMessage());
            }
        }

        if (!catalog.isEmpty()) {
            System.out.println(
                    "Loaded " + catalog.size() + " ability definitions from: " + abilitiesDir.toAbsolutePath());
        }
        return catalog;
    }

    private static HeroAbilitiesEntry enrichAbilities(
            HeroProfile profile,
            Map<String, AbilityData> abilitiesCatalog,
            Map<String, AbilityDisplayMetadata> abilityDisplayLookup,
            Map<String, String> mowSecondaryLookup,
            Path abilitiesDir,
            ObjectMapper mapper,
            Map<String, AbilityData> abilityFileCache) {
        HeroAbilitiesEntry raw = profile.abilities;
        DetailedHeroFile details = profile.details;
        PlayerUnit pu = profile.playerUnit;
        boolean isMoW = profile.traits.stream().anyMatch(t -> "MachineOfWar".equalsIgnoreCase(t.id()));

        String activeId = raw != null ? raw.activeAbility() : null;
        if ((activeId == null || activeId.isBlank()) && details != null) {
            if (details.activeAbility() != null && !details.activeAbility().isBlank()) {
                activeId = details.activeAbility();
            } else if (details.activeAbilities() != null && !details.activeAbilities().isEmpty()) {
                activeId = details.activeAbilities().get(0);
            } else if (details.mowActiveAbility() != null && !details.mowActiveAbility().isEmpty()) {
                activeId = details.mowActiveAbility().get(0);
            }
        }
        if ((activeId == null || activeId.isBlank())
                && isMoW
                && pu != null
                && pu.abilities() != null
                && !pu.abilities().isEmpty()) {
            activeId = pu.abilities().get(0).id();
        }
        AbilityData activeData = resolveAbilityData(
                activeId,
                raw != null ? raw.activeAbilityData() : null,
                abilitiesCatalog,
                abilityDisplayLookup,
                abilitiesDir,
                mapper,
                abilityFileCache);

        String secondaryId = raw != null ? raw.secondaryAbility() : null;
        if ((secondaryId == null || secondaryId.isBlank()) && details != null) {
            if (details.mowActiveAbility() != null) {
                for (String candidate : details.mowActiveAbility()) {
                    if (candidate != null && !candidate.isBlank() && !candidate.equalsIgnoreCase(activeId)) {
                        secondaryId = candidate;
                        break;
                    }
                }
            }
            if ((secondaryId == null || secondaryId.isBlank())
                    && details.activeAbilities() != null
                    && details.activeAbilities().size() > 1) {
                secondaryId = details.activeAbilities().get(1);
            }
        }
        if ((secondaryId == null || secondaryId.isBlank())
                && isMoW
                && pu != null
                && pu.abilities() != null
                && pu.abilities().size() > 1) {
            secondaryId = pu.abilities().get(1).id();
        }
        if ((secondaryId == null || secondaryId.isBlank()) && isMoW && mowSecondaryLookup != null) {
            if (activeId != null && !activeId.isBlank()) {
                secondaryId = mowSecondaryLookup.get("ability:" + activeId.toLowerCase());
            }
            if ((secondaryId == null || secondaryId.isBlank()) && details != null
                    && details.factionId() != null && profile.name != null) {
                secondaryId = mowSecondaryLookup.get(
                        "unit:" + details.factionId().toLowerCase() + "|" + normalizeKey(profile.name));
            }
        }
        AbilityData secondaryData = resolveAbilityData(
                secondaryId,
                raw != null ? raw.secondaryAbilityData() : null,
                abilitiesCatalog,
                abilityDisplayLookup,
                abilitiesDir,
                mapper,
                abilityFileCache);

        String passiveId = raw != null ? raw.passiveAbility() : null;
        if ((passiveId == null || passiveId.isBlank()) && details != null) {
            if (details.passiveAbility() != null && !details.passiveAbility().isBlank()) {
                passiveId = details.passiveAbility();
            } else if (details.passiveAbilities() != null && !details.passiveAbilities().isEmpty()) {
                passiveId = details.passiveAbilities().get(0);
            }
        }
        AbilityData passiveData = resolveAbilityData(
                passiveId,
                raw != null ? raw.passiveAbilityData() : null,
                abilitiesCatalog,
                abilityDisplayLookup,
                abilitiesDir,
                mapper,
                abilityFileCache);

        Set<String> nonMythicLower = new LinkedHashSet<>();
        addLowerIfPresent(nonMythicLower, activeId, activeData);
        addLowerIfPresent(nonMythicLower, secondaryId, secondaryData);
        addLowerIfPresent(nonMythicLower, passiveId, passiveData);

        Set<String> mythicIds = new LinkedHashSet<>();
        if (raw != null) {
            if (raw.mythicAbility() != null && !raw.mythicAbility().isBlank()) {
                mythicIds.add(raw.mythicAbility());
            }
            if (raw.mythicAbilities() != null) {
                for (String id : raw.mythicAbilities()) {
                    if (id != null && !id.isBlank()) {
                        mythicIds.add(id);
                    }
                }
            }
        }
        if (details != null && details.mythicAbilities() != null) {
            for (String id : details.mythicAbilities()) {
                if (id != null && !id.isBlank()) {
                    mythicIds.add(id);
                }
            }
        }
        if (pu != null && pu.abilities() != null) {
            for (PlayerAbility pa : pu.abilities()) {
                if (pa.id() != null && !pa.id().isBlank() && !nonMythicLower.contains(pa.id().toLowerCase())) {
                    mythicIds.add(pa.id());
                }
            }
        }

        Map<String, AbilityData> mythicDataMap = new LinkedHashMap<>();
        if (raw != null && raw.mythicAbilitiesData() != null) {
            mythicDataMap.putAll(raw.mythicAbilitiesData());
        }
        if (raw != null && raw.mythicAbility() != null && raw.mythicAbilityData() != null) {
            mythicDataMap.putIfAbsent(raw.mythicAbility(), raw.mythicAbilityData());
        }
        for (String mythicId : mythicIds) {
            if (!mythicDataMap.containsKey(mythicId)) {
                AbilityData loaded = resolveAbilityData(
                        mythicId, null, abilitiesCatalog, abilityDisplayLookup, abilitiesDir, mapper, abilityFileCache);
                if (loaded != null) {
                    mythicDataMap.put(mythicId, loaded);
                }
            }
        }

        if (raw == null
                && activeId == null
                && secondaryId == null
                && passiveId == null
                && mythicIds.isEmpty()) {
            return null;
        }

        String entryName = raw != null && raw.name() != null ? raw.name() : profile.name;
        String primaryMythicId = mythicIds.isEmpty() ? null : mythicIds.iterator().next();
        AbilityData primaryMythicData = primaryMythicId != null ? mythicDataMap.get(primaryMythicId) : null;

        return new HeroAbilitiesEntry(
                entryName,
                activeId,
                activeData,
                secondaryId,
                secondaryData,
                passiveId,
                passiveData,
                primaryMythicId,
                primaryMythicData,
                new ArrayList<>(mythicIds),
                mythicDataMap);
    }

    private static void addLowerIfPresent(Set<String> target, String abilityId, AbilityData data) {
        if (abilityId != null && !abilityId.isBlank()) {
            target.add(abilityId.toLowerCase());
        }
        if (data != null && data.gameId() != null && !data.gameId().isBlank()) {
            target.add(data.gameId().toLowerCase());
        }
    }

    private static AbilityData resolveAbilityData(
            String abilityId,
            AbilityData existing,
            Map<String, AbilityData> abilitiesCatalog,
            Map<String, AbilityDisplayMetadata> abilityDisplayLookup,
            Path abilitiesDir,
            ObjectMapper mapper,
            Map<String, AbilityData> abilityFileCache) {
        if (existing != null) {
            return existing;
        }
        if (abilityId == null || abilityId.isBlank()) {
            return null;
        }
        String lowerId = abilityId.toLowerCase();
        AbilityData resolved = abilitiesCatalog.get(lowerId);
        if (resolved == null) {
            resolved = loadAbilityFromDisk(abilityId, abilitiesDir, mapper, abilityFileCache);
        }

        AbilityDisplayMetadata displayMeta = abilityDisplayLookup != null ? abilityDisplayLookup.get(lowerId) : null;
        if (resolved == null && displayMeta != null && displayMeta.description() != null
                && !displayMeta.description().isBlank()) {
            return new AbilityData(
                    displayMeta.displayName(),
                    displayMeta.gameId() != null ? displayMeta.gameId() : abilityId,
                    null,
                    displayMeta.description(),
                    Map.of(),
                    Map.of(),
                    List.of());
        }
        if (resolved != null && displayMeta != null
                && ((resolved.name() == null || resolved.name().isBlank())
                        || (resolved.description() == null || resolved.description().isBlank()))) {
            return new AbilityData(
                    (resolved.name() != null && !resolved.name().isBlank()) ? resolved.name()
                            : displayMeta.displayName(),
                    resolved.gameId() != null ? resolved.gameId() : displayMeta.gameId(),
                    resolved.attackRangeType(),
                    (resolved.description() != null && !resolved.description().isBlank())
                            ? resolved.description()
                            : displayMeta.description(),
                    resolved.constants(),
                    resolved.variables(),
                    resolved.variablesAffectedByRarityBonus());
        }
        return resolved;
    }

    private static AbilityData loadAbilityFromDisk(
            String abilityId,
            Path abilitiesDir,
            ObjectMapper mapper,
            Map<String, AbilityData> cache) {
        if (abilityId == null || abilityId.isBlank() || !Files.isDirectory(abilitiesDir)) {
            return null;
        }
        if (cache.containsKey(abilityId)) {
            return cache.get(abilityId);
        }
        Path candidate = abilitiesDir.resolve(abilityId + ".json");
        AbilityData parsed = null;
        if (Files.exists(candidate)) {
            try {
                parsed = mapper.readValue(candidate.toFile(), AbilityData.class);
            } catch (IOException e) {
                System.out.println("Warning: Failed to parse ability file " + candidate + ": " + e.getMessage());
            }
        }
        cache.put(abilityId, parsed);
        return parsed;
    }

    private static String formatFallbackName(String raw) {
        if (raw == null || raw.isBlank()) {
            return "Unknown";
        }
        return raw.replaceAll("([a-z])([A-Z])", "$1 $2");
    }

    private static String normalizeKey(String s) {
        return s.toLowerCase().replaceAll("[^a-z0-9]", "");
    }
}