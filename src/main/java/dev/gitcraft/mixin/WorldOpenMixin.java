package dev.gitcraft.mixin;
import dev.gitcraft.client.GitCraft;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.server.integrated.IntegratedServerLoader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(IntegratedServerLoader.class)
abstract class WorldOpenMixin {
    @Inject(method = "start(Lnet/minecraft/client/gui/screen/Screen;Ljava/lang/String;)V", at = @At("HEAD"), cancellable = true)
    private void gitcraft$checkWorld(Screen parent, String folder, CallbackInfo ci) {
        if (GitCraft.intercept(parent, folder)) ci.cancel();
    }
}

