package dev.starbeam.engine.brick;

/** Called once, before the brick graph is built, to paint the initial solid bitmap. */
@FunctionalInterface
public interface WorldInitializer {
    void initialize(SolidBitmap bitmap);

    WorldInitializer EMPTY = bitmap -> {
    };
}
