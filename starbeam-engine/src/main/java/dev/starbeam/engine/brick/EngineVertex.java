package dev.starbeam.engine.brick;

import com.github.btrekkie.connectivity.ConnVertex;

/** A dynamic-graph vertex carrying the dense component id used by the brick layer. */
final class EngineVertex extends ConnVertex {
    final long id;

    EngineVertex(long id) {
        this.id = id;
    }
}
