package dev.alphasucks.svcaerofix;

import de.maxhenkel.voicechat.api.ForgeVoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartingEvent;

@ForgeVoicechatPlugin
public final class SableVoicechatPlugin implements VoicechatPlugin {

    @Override
    public String getPluginId() {
        return VoicechatAeronauticsFix.MOD_ID;
    }

    @Override
    public void registerEvents(final EventRegistration registration) {
        registration.registerEvent(VoicechatServerStartingEvent.class, this::onServerStarting);
    }

    private void onServerStarting(final VoicechatServerStartingEvent event) {
        // Another plugin that brings its own socket (a proxy, for example) knows better: leave it alone.
        if (event.getSocketImplementation() == null) {
            event.setSocketImplementation(new SharedPortSocket());
        }
    }
}
