import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.resources.ResourceLocation;
import org.lytharalab.gfbs.gltf.api.io.GltfResolver;
import org.lytharalab.gfbs.gltf.api.io.ModelImporter;
import org.lytharalab.gfbs.gltf.api.model.GltfAsset;
import org.lytharalab.gfbs.gltf.api.model.GltfMaterial;
import org.lytharalab.gfbs.gltf.api.model.GltfNode;

/**
 * 离线验证 GFBS 的 OBJ 导入器能否解析 CC_RC 的组件模型。
 *
 * 目的：在启动 Minecraft 之前就把「mtllib 找不到 / map_Kd 找不到 /
 * 组名→节点名不对」这类问题暴露出来，避免只能在游戏里靠截图猜。
 *
 * 不依赖 Minecraft 运行时：用一个最小的 ResourceLocation 桩把资源根目录
 * 映射成 cc_rc 命名空间的资源查找路径。
 *
 * 用法：java -cp <probe-classes>:<gfbs jar> GfbsObjProbe <assetsRoot>
 */
public final class GfbsObjProbe {

    public static void main(String[] args) throws Exception {
        Path modelsDir = Paths.get(args[0]);
        ModelImporter importer = newLoader().loadClass(
                "org.lytharalab.gfbs.gltf.core.io.ObjAssetImporter")
                .asSubclass(ModelImporter.class)
                .getDeclaredConstructor().newInstance();

        List<Path> objs = new ArrayList<>();
        try (var stream = Files.list(modelsDir)) {
            stream.filter(p -> p.getFileName().toString().endsWith(".obj")).sorted()
                    .forEach(objs::add);
        }

        int ok = 0;
        int failed = 0;
        for (Path obj : objs) {
            String name = obj.getFileName().toString();
            ResourceLocation id = new ResourceLocation("cc_rc", "models/console_parts/" + name);
            try {
                GltfAsset asset = importer.load(id, RESOLVER(modelsDir));
                int matTex = 0;
                for (GltfMaterial material : asset.materials()) {
                    if (material.baseColorTexture() >= 0) {
                        matTex++;
                    }
                }
                Map<String, Integer> nodeNames = new LinkedHashMap<>();
                for (GltfNode node : asset.nodes()) {
                    nodeNames.merge(node.name(), 1, Integer::sum);
                }
                System.out.printf("OK   %-30s nodes=%-3d materials=%-2d textured=%d%n",
                        name, asset.nodes().size(), asset.materials().size(), matTex);
                System.out.println("     nodes: " + String.join(", ", nodeNames.keySet()));
                ok++;
            } catch (Throwable error) {
                System.out.printf("FAIL %-30s %s%n", name, error);
                Throwable cause = error.getCause();
                while (cause != null) {
                    System.out.println("       caused by: " + cause);
                    cause = cause.getCause();
                }
                failed++;
            }
        }
        System.out.printf("%nSUMMARY ok=%d failed=%d total=%d%n", ok, failed, objs.size());
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** 资源解析：把 cc_rc:models/console_parts/x.obj 映射到 modelsDir/x.obj。 */
    private static GltfResolver RESOLVER(Path modelsDir) {
        return location -> {
            String path = location.getPath();
            String prefix = "models/console_parts/";
            if (!path.startsWith(prefix)) {
                throw new IOException("unexpected resource path: " + path);
            }
            File file = modelsDir.resolve(path.substring(prefix.length())).toFile();
            if (!file.isFile()) {
                throw new IOException("missing resource: " + path + " (" + file + ")");
            }
            return new FileInputStream(file);
        };
    }

    private static ClassLoader newLoader() throws Exception {
        String jar = System.getProperty("gfbs.jar");
        URL[] urls = {new File(jar).toURI().toURL()};
        return new URLClassLoader(urls, GfbsObjProbe.class.getClassLoader());
    }

    private GfbsObjProbe() {
    }

    private static void unused(InputStream stream) {
        // 保持 InputStream 引用（避免 IDE 报未使用导入）
        if (stream != null) {
            try {
                stream.close();
            } catch (IOException ignored) {
                // probe only
            }
        }
    }
}
