package net.minecraft.resources;

import java.util.Objects;

/**
 * 离线探针用的 ResourceLocation 桩。
 *
 * GFBS 的 ObjAssetImporter 在字节码里调用的是 SRG 名 m_135815_ / m_135827_，
 * 分别代表 getNamespace() / getPath()；探针把它当成命名空间与路径的存取器即可。
 */
public final class ResourceLocation implements Comparable<ResourceLocation> {
    private final String namespace;
    private final String path;

    public ResourceLocation(String namespace, String path) {
        this.namespace = namespace;
        this.path = path;
    }

    public static ResourceLocation fromNamespaceAndPath(String namespace, String path) {
        return new ResourceLocation(namespace, path);
    }

    public static ResourceLocation tryParse(String value) {
        int i = value.indexOf(':');
        return i < 0 ? new ResourceLocation("minecraft", value)
                : new ResourceLocation(value.substring(0, i), value.substring(i + 1));
    }

    /** SRG: getPath() */
    public String m_135815_() { return this.path; }
    /** SRG: getNamespace() */
    public String m_135827_() { return this.namespace; }

    public String getNamespace() { return this.namespace; }
    public String getPath() { return this.path; }
    public String toString() { return this.namespace + ":" + this.path; }

    @Override public int compareTo(ResourceLocation o) { return toString().compareTo(o.toString()); }
    @Override public boolean equals(Object o) {
        return o instanceof ResourceLocation r && r.namespace.equals(namespace) && r.path.equals(path);
    }
    @Override public int hashCode() { return Objects.hash(namespace, path); }
}
