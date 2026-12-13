package dev.gitcraft.server.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.gitcraft.server.GitCraftServer;
import net.minecraft.server.Main;
import net.minecraft.world.level.storage.LevelStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import java.io.IOException;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Main.class)
abstract class StartupMixin {
    // At SERVER_STARTING the level metadata and datapacks have already been loaded.
    @WrapOperation(method = "main", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/storage/LevelStorage;createSession(Ljava/lang/String;)Lnet/minecraft/world/level/storage/LevelStorage$Session;"))
    private static LevelStorage.Session gitcraft$open(LevelStorage storage, String name,
                                                      Operation<LevelStorage.Session> original) throws IOException {
        GitCraftServer.prepare(storage.getSavesDirectory(), name);
        return original.call(storage, name);
    }

    @Inject(method = "main", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/server/MinecraftServer;startServer(Ljava/util/function/Function;)Lnet/minecraft/server/MinecraftServer;"))
    private static void gitcraft$handoff(String[] args, CallbackInfo ci) {
        GitCraftServer.serverThreadStarted();
    }

    @Inject(method = "main", at = @At("RETURN"))
    private static void gitcraft$cleanup(String[] args, CallbackInfo ci) {
        GitCraftServer.mainReturned();
    }
}
