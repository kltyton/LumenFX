package com.kltyton.lumenfx.client.surface.policy;

/** Global policy for applying generic entity surface effects. */
public enum EntitySurfaceMode {
    /** Apply only when an authored profile matches; API rules may opt targets in. */
    DEFAULT,
    /** Apply to every target except explicit exclusions. */
    ALL,
    /** Hard stop, including authored profiles and API opt-ins. */
    OFF,
    /** Apply only to targets matched by explicit type or UUID selections. */
    SELECTED
}
