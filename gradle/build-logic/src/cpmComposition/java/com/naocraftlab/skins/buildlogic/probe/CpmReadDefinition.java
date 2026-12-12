package com.naocraftlab.skins.buildlogic.probe;

import com.tom.cpm.shared.config.BuiltInSafetyProfiles;
import com.tom.cpm.shared.config.PlayerSpecificConfigKey;
import com.tom.cpm.shared.definition.ModelDefinition;
import com.tom.cpm.shared.definition.SafetyException;

final class CpmReadDefinition extends ModelDefinition {
    @Override public <V> void check(PlayerSpecificConfigKey<V> key, V value, SafetyException.BlockReason reason) {
        if (!(value instanceof Integer size) || !(key.getValue(BuiltInSafetyProfiles.MEDIUM) instanceof Integer maximum)
                || size < 0 || size > maximum) throw new SafetyException(reason);
    }
}
