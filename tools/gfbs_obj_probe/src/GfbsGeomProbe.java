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
import java.util.List;

import net.minecraft.resources.ResourceLocation;
import org.lytharalab.gfbs.gltf.api.io.GltfResolver;
import org.lytharalab.gfbs.gltf.api.io.ModelImporter;
import org.lytharalab.gfbs.gltf.api.model.GltfAsset;
import org.lytharalab.gfbs.gltf.api.model.GltfMesh;
import org.lytharalab.gfbs.gltf.api.model.GltfNode;
import org.lytharalab.gfbs.gltf.api.model.GltfPrimitive;

/**
 * 直接对比「GFBS 的 OBJ 导入器」与「CC_RC 内置解析器」对同一个 OBJ 的理解。
 *
 * 用途：接管后模型显示错位 / 尺寸不对时，先确认两边解析出的几何是否一致。
 * 重点检查两件事：
 *   1. 顶点包围盒（GFBS 不做任何居中/贴面，全靠调用方按包围盒对齐）
 *   2. 节点（= OBJ 的 o/g + usemtl 组合）的包围盒 —— 若某节点的包围盒明显大于
 *      整体模型，说明分组被错误合并，动画会把整块几何一起拖动
 *
 * 这里只统计，不渲染，所以不需要 Minecraft 运行时。
 */
public final class GfbsGeomProbe {

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.out.println("usage: GfbsGeomProbe <modelsDir> <objName> [objName...]");
            System.exit(2);
        }
        Path modelsDir = Paths.get(args[0]);
        ModelImporter importer = newLoader().loadClass(
                "org.lytharalab.gfbs.gltf.core.io.ObjAssetImporter")
                .asSubclass(ModelImporter.class)
                .getDeclaredConstructor().newInstance();

        for (int i = 1; i < args.length; i++) {
            String name = args[i];
            ResourceLocation id = new ResourceLocation("cc_rc", "models/console_parts/" + name);
            GltfAsset asset = importer.load(id, RESOLVER(modelsDir));
            System.out.println("========== " + name + " ==========");

            float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY;
            float minZ = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
            float maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
            int totalTris = 0;

            for (int nodeIndex = 0; nodeIndex < asset.nodes().size(); nodeIndex++) {
                GltfNode node = asset.nodes().get(nodeIndex);
                float nMinX = Float.POSITIVE_INFINITY, nMinY = Float.POSITIVE_INFINITY;
                float nMinZ = Float.POSITIVE_INFINITY, nMaxX = Float.NEGATIVE_INFINITY;
                float nMaxY = Float.NEGATIVE_INFINITY, nMaxZ = Float.NEGATIVE_INFINITY;
                int nTris = 0;
                int nVerts = 0;
                for (int meshIndex : node.meshes()) {
                    GltfMesh mesh = asset.meshes().get(meshIndex);
                    for (GltfPrimitive primitive : mesh.primitives()) {
                        float[] positions = primitive.positions();
                        nVerts += primitive.vertexCount();
                        nTris += primitive.indexCount() / 3;
                        for (int v = 0; v + 2 < positions.length; v += 3) {
                            float x = positions[v], y = positions[v + 1], z = positions[v + 2];
                            nMinX = Math.min(nMinX, x); nMaxX = Math.max(nMaxX, x);
                            nMinY = Math.min(nMinY, y); nMaxY = Math.max(nMaxY, y);
                            nMinZ = Math.min(nMinZ, z); nMaxZ = Math.max(nMaxZ, z);
                        }
                    }
                }
                if (nTris == 0) {
                    continue;
                }
                totalTris += nTris;
                minX = Math.min(minX, nMinX); maxX = Math.max(maxX, nMaxX);
                minY = Math.min(minY, nMinY); maxY = Math.max(maxY, nMaxY);
                minZ = Math.min(minZ, nMinZ); maxZ = Math.max(maxZ, nMaxZ);
                System.out.printf("  node[%d] %-22s tris=%-4d verts=%-4d "
                                + "x[%.4f,%.4f] y[%.4f,%.4f] z[%.4f,%.4f]%n",
                        nodeIndex, node.name(), nTris, nVerts,
                        nMinX, nMaxX, nMinY, nMaxY, nMinZ, nMaxZ);
            }
            System.out.printf("  TOTAL tris=%d%n", totalTris);
            System.out.printf("  BBOX x[%.4f,%.4f] y[%.4f,%.4f] z[%.4f,%.4f]%n",
                    minX, maxX, minY, maxY, minZ, maxZ);
            System.out.printf("  ALIGN minX=%.4f centerY=%.4f centerZ=%.4f size(X,Y,Z)=(%.4f,%.4f,%.4f)%n",
                    minX, (minY + maxY) / 2.0F, (minZ + maxZ) / 2.0F,
                    maxX - minX, maxY - minY, maxZ - minZ);
            System.out.println();
        }
    }

    private static GltfResolver RESOLVER(Path modelsDir) {
        return location -> {
            String path = location.getPath();
            String prefix = "models/console_parts/";
            if (!path.startsWith(prefix)) {
                throw new IOException("unexpected resource path: " + path);
            }
            File file = modelsDir.resolve(path.substring(prefix.length())).toFile();
            if (!file.isFile()) {
                throw new IOException("missing resource: " + path);
            }
            return new FileInputStream(file);
        };
    }

    private static ClassLoader newLoader() throws Exception {
        URL[] urls = {new File(System.getProperty("gfbs.jar")).toURI().toURL()};
        return new URLClassLoader(urls, GfbsGeomProbe.class.getClassLoader());
    }

    private GfbsGeomProbe() {
    }
}
