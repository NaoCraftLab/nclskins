package com.naocraftlab.skins.compat.client.identifier;

import com.naocraftlab.skins.client.NativePlayerSkinLifecycle;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;

public interface TextureRegistrationAccess {
    Ownership nclskins$textureRegistration(Ownership ownership);
    boolean nclskins$isRegistered(Identifier location, AbstractTexture texture);

    final class Ownership {
        private final Identifier location;
        private final NativePlayerSkinLifecycle.Registration registration;
        private AbstractTexture texture;

        public Ownership(Identifier location) {
            this.location = location;
            registration = NativePlayerSkinLifecycle.registration(location.toString()).orElseThrow();
        }

        public boolean matches(Identifier location) { return this.location.equals(location); }
        public AbstractTexture texture() { return texture; }
        public void registered(AbstractTexture texture) {
            if (this.texture == null) this.texture = texture;
        }

        public boolean mayRegister() {
            return NativePlayerSkinLifecycle.registration(location.toString()).orElse(null) == registration
                    && (registration.state() == NativePlayerSkinLifecycle.State.PENDING
                    || registration.state() == NativePlayerSkinLifecycle.State.READY);
        }
    }
}
