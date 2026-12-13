package dev.gitcraft.core;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtIo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

final class AccountScenario {
    static void run(Path world) throws Exception {
        UUID offline = UUID.randomUUID(), licensed = UUID.randomUUID();
        Path players = Files.createDirectories(world.resolve("playerdata"));
        Path src = players.resolve(offline + ".dat"), dest = players.resolve(licensed + ".dat");
        var old = new NbtCompound();
        old.putUuid("UUID", offline);
        old.putInt("XpLevel", 15);
        old.putString("mod:payload", "example");
        NbtIo.writeCompressed(old, src.toFile());
        byte[] backup = Files.readAllBytes(src);
        for (String sub : new String[]{"stats", "advancements"})
            Files.writeString(Files.createDirectories(world.resolve(sub)).resolve(offline + ".json"), "{}");
        AccountLinks.migrate(world, offline, licensed);
        var converted = NbtIo.readCompressed(dest.toFile());
        if (!licensed.equals(converted.getUuid("UUID")) || converted.getInt("XpLevel") != 15
                || !converted.getString("mod:payload").equals("example")
                || !java.util.Arrays.equals(backup, Files.readAllBytes(src)))
            throw new AssertionError("incorrect migration");
        for (String sub : new String[]{"stats", "advancements"})
            if (!Files.readString(world.resolve(sub + "/" + licensed + ".json")).equals("{}"))
                throw new AssertionError("missing " + sub);
        converted.putInt("XpLevel", 59);
        NbtIo.writeCompressed(converted, dest.toFile());
        try {
            AccountLinks.migrate(world, offline, licensed);
            throw new AssertionError("overwrote licensed save");
        } catch (IOException expected) {
            if (NbtIo.readCompressed(dest.toFile()).getInt("XpLevel") != 59) throw expected;
        }

        System.out.println("PASS: profile migration, licensed priority");
    }
}
