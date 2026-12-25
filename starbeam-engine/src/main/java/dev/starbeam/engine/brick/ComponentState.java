package dev.starbeam.engine.brick;

/**
 * The only augmentation values in the dynamic connectivity graph. They form a commutative,
 * associative OR-like monoid: EXTERNAL dominates, then SEALED, then INACTIVE.
 */
enum ComponentState {
    INACTIVE,
    SEALED,
    EXTERNAL;

    static ComponentState combine(Object a, Object b) {
        ComponentState x = (ComponentState) a;
        ComponentState y = (ComponentState) b;
        if (x == EXTERNAL || y == EXTERNAL) {
            return EXTERNAL;
        }
        if (x == SEALED || y == SEALED) {
            return SEALED;
        }
        return INACTIVE;
    }
}
