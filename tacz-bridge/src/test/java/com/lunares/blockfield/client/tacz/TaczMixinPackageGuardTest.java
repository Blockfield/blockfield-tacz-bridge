package com.lunares.blockfield.client.tacz;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;

/**
 * Mixin forbids direct references to plain classes in a mixin package (IllegalClassLoadError,
 * T-536): only {@code @Mixin}/{@code @Pseudo} types and the config plugin may live in {@code
 * client.tacz}.
 */
class TaczMixinPackageGuardTest {
    @Test
    void mixinPackageHoldsOnlyMixinsAndPlugin() throws Exception {
        // Anchor on a main class: the test output also contains this package, and scanning it
        // would flag the test classes themselves.
        var probe = TaczClientMixinPlugin.class.getResource("TaczClientMixinPlugin.class");
        if (probe == null) fail("main tacz package not on test classpath");
        var anchor = "/com/lunares/blockfield/client/tacz/";
        var url = new URI(probe.toString().replace("TaczClientMixinPlugin.class", "")).toURL();
        List<String> offenders = new ArrayList<>();
        try (var fs =
                "jar".equals(url.getProtocol())
                        ? java.nio.file.FileSystems.newFileSystem(
                                URI.create(url.toString().split("!")[0]), java.util.Map.of())
                        : null) {
            Path dir = fs != null ? fs.getPath(anchor) : Path.of(url.toURI()).toAbsolutePath();
            try (var stream = Files.list(dir)) {
                for (Path entry : stream.toList()) {
                    String file = entry.getFileName().toString();
                    if (!file.endsWith(".class") || file.contains("$")) continue;
                    String binary =
                            "com.lunares.blockfield.client.tacz."
                                    + file.substring(0, file.length() - 6);
                    if (!isMixinOrPlugin(binary)) offenders.add(binary);
                }
            }
        }
        assertTrue(offenders.isEmpty(), "non-mixin classes in tacz mixin package: " + offenders);
    }

    private static boolean isMixinOrPlugin(String binary) throws Exception {
        String resource = "/" + binary.replace('.', '/') + ".class";
        try (var in = TaczMixinPackageGuardTest.class.getResourceAsStream(resource)) {
            if (in == null) fail("missing class bytes: " + binary);
            var node = new ClassNode();
            new ClassReader(in).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG);
            if (node.interfaces != null
                    && node.interfaces.contains(
                            "org/spongepowered/asm/mixin/extensibility/IMixinConfigPlugin"))
                return true;
            if (has(node.visibleAnnotations, "Lorg/spongepowered/asm/mixin/Mixin;")) return true;
            if (has(node.visibleAnnotations, "Lorg/spongepowered/asm/mixin/Pseudo;")) return true;
            if (has(node.invisibleAnnotations, "Lorg/spongepowered/asm/mixin/Mixin;")) return true;
            if (has(node.invisibleAnnotations, "Lorg/spongepowered/asm/mixin/Pseudo;")) return true;
            return false;
        }
    }

    private static boolean has(List<AnnotationNode> annotations, String desc) {
        if (annotations == null) return false;
        return annotations.stream().anyMatch(a -> desc.equals(a.desc));
    }
}
