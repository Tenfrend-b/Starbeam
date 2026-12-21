package dev.starbeam.forge;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Version-neutral block lookup for the Mojang-name builds (1.20.6 / 26.x), where the registry-id
 * class is {@code net.minecraft.resources.ResourceLocation} up to 1.20.6 and
 * {@code net.minecraft.resources.Identifier} from 26.x. Reflection keeps one {@code Compat} source
 * compiling for both without naming either type.
 */
final class ForgeRegistryLookup {

    private static volatile boolean initialised;
    private static volatile Object blocksRegistry;
    private static volatile Method getValue;
    private static volatile Method idFactory;
    private static volatile Constructor<?> idCtor;

    private ForgeRegistryLookup() {
    }

    /** Resolves a block by bare or namespaced id; returns the platform Block object or null. */
    static Object block(String id) {
        init();
        if (blocksRegistry == null || getValue == null) {
            return null;
        }
        String ns = "minecraft";
        String path = id;
        int colon = id.indexOf(':');
        if (colon >= 0) {
            ns = id.substring(0, colon);
            path = id.substring(colon + 1);
        }
        try {
            Object key;
            if (idFactory != null) {
                // ResourceLocation.parse / Identifier.parse (one-arg) or fromNamespaceAndPath (two-arg).
                try {
                    key = idFactory.getParameterCount() == 1
                            ? idFactory.invoke(null, id)
                            : idFactory.invoke(null, ns, path);
                } catch (IllegalArgumentException e) {
                    key = idFactory.getParameterCount() == 1
                            ? idFactory.invoke(null, ns + ":" + path)
                            : idFactory.invoke(null, ns, path);
                }
            } else if (idCtor != null) {
                key = idCtor.getParameterCount() == 1 ? idCtor.newInstance(id) : idCtor.newInstance(ns, path);
            } else {
                return null;
            }
            return getValue.invoke(blocksRegistry, key);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void init() {
        if (initialised) {
            return;
        }
        synchronized (ForgeRegistryLookup.class) {
            if (initialised) {
                return;
            }
            try {
                Class<?> fr = Class.forName("net.minecraftforge.registries.ForgeRegistries");
                Field blocks = fr.getField("BLOCKS");
                Object registry = blocks.get(null);
                Class<?> idType;
                try {
                    idType = Class.forName("net.minecraft.resources.Identifier");
                } catch (ClassNotFoundException e) {
                    idType = Class.forName("net.minecraft.resources.ResourceLocation");
                }
                Class<?> registryInterface = Class.forName("net.minecraftforge.registries.IForgeRegistry");
                Method gv = registryInterface.getMethod("getValue", idType);
                Method factory = null;
                for (String name : new String[] {"parse", "fromNamespaceAndPath", "tryParse"}) {
                    try {
                        Method m = idType.getMethod(name, String.class);
                        factory = m;
                        break;
                    } catch (NoSuchMethodException ignored) {
                        // try next
                    }
                }
                if (factory == null) {
                    try {
                        factory = idType.getMethod("fromNamespaceAndPath", String.class, String.class);
                    } catch (NoSuchMethodException ignored) {
                        // fall back to constructor
                    }
                }
                Constructor<?> ctor = null;
                if (factory == null) {
                    try {
                        ctor = idType.getConstructor(String.class, String.class);
                    } catch (NoSuchMethodException e) {
                        try {
                            ctor = idType.getConstructor(String.class);
                        } catch (NoSuchMethodException ignored) {
                            // unavailable
                        }
                    }
                }
                blocksRegistry = registry;
                getValue = gv;
                idFactory = factory;
                idCtor = ctor;
            } catch (Throwable t) {
                blocksRegistry = null;
                getValue = null;
            } finally {
                initialised = true;
            }
        }
    }
}
