package club.heiqi.qz_architect.client.appearance;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.IIcon;
import net.minecraft.util.MathHelper;
import net.minecraft.util.ResourceLocation;

import cpw.mods.fml.client.FMLClientHandler;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;

/**
 * 将原版模型的白名单实体 PNG 拼入方块图集，供同一 atlas 的 ghost mesh 使用。
 *
 * <p>
 * 每次方块 {@code TextureStitchEvent.Pre} 注册一次新 sprite，更新当轮图集引用。
 * {@link #icon(String)} 在当轮 stitch 完成后可用；icon、UV、模型与 mesh 缓存随标准 stitch 失效。
 * 全部访问归客户端资源加载／渲染线程，按宿主顺序执行。当前 {@code IResourceManager} 按白名单完整路径
 * {@code minecraft:textures/...png} 读取资源，资源包负责资产与覆盖，玩家皮肤由宿主管理。
 * </p>
 *
 * <p>
 * 像素来源限于 PNG 静态整图并保留 ARGB。icon 暴露原图实际宽高与 UV 范围，
 * {@code getInterpolatedU/V(0..16)} 映射整张原图，面 UV 归一化由模型负责。矩形与非二次幂图片
 * 在内部补边为方形二次幂 sprite，解决 1.7.10 Stitcher 旋转矩形而标准上传保持像素原向的错位。
 * 输入至多 32 MiB、原图每边为 1..2048 像素，超限报告加载失败。mipmap 生成、stitch、上传
 * 与帧数据释放归标准 TextureMap 流程，图集容量不足由 stitch 报错。
 * </p>
 */
@SideOnly(Side.CLIENT)
public final class VanillaGhostTextures {

    // 解码前校验尺寸与输入长度，超限记录加载失败；像素按原尺寸保留。
    private static final int MAX_IMAGE_SIDE = 2048;
    private static final int MAX_PNG_BYTES = 32 * 1024 * 1024;
    private static final String SPRITE_PREFIX = "qz_architect:ghost/vanilla/";
    private static final Set<String> RESOURCE_PATHS = Collections.unmodifiableSet(
        new LinkedHashSet<>(
            Arrays.asList(
                "minecraft:textures/entity/chest/normal.png",
                "minecraft:textures/entity/chest/normal_double.png",
                "minecraft:textures/entity/chest/trapped.png",
                "minecraft:textures/entity/chest/trapped_double.png",
                "minecraft:textures/entity/chest/ender.png",
                "minecraft:textures/entity/chest/christmas.png",
                "minecraft:textures/entity/chest/christmas_double.png",
                "minecraft:textures/entity/sign.png",
                "minecraft:textures/entity/enchanting_table_book.png",
                "minecraft:textures/entity/end_portal.png",
                "minecraft:textures/environment/end_sky.png",
                "minecraft:textures/entity/skeleton/skeleton.png",
                "minecraft:textures/entity/skeleton/wither_skeleton.png",
                "minecraft:textures/entity/zombie/zombie.png",
                "minecraft:textures/entity/steve.png",
                "minecraft:textures/entity/creeper/creeper.png")));

    private static Map<String, PngSprite> sprites = Collections.emptyMap();
    private static TextureMap blockAtlas;

    private VanillaGhostTextures() {}

    /**
     * 在方块图集 Pre 中注册本轮的新 sprite；物品图集调用无操作。
     *
     * <p>
     * TextureMap 在每次 Pre 前清空注册表；setTextureEntry 遇到已有身份返回 false，
     * 同轮重复注册或命名冲突时抛出异常。
     * </p>
     */
    public static void register(TextureMap map) {
        Objects.requireNonNull(map, "map");
        if (map.getTextureType() != 0) return;
        sprites = Collections.emptyMap();
        blockAtlas = null;
        Map<String, PngSprite> replacement = new LinkedHashMap<>();
        for (String resourcePath : RESOURCE_PATHS) {
            ResourceLocation source = new ResourceLocation(resourcePath);
            String spriteName = SPRITE_PREFIX + source.getResourcePath();
            PngSprite sprite = new PngSprite(spriteName, source);
            if (!map.setTextureEntry(spriteName, sprite)) {
                throw new IllegalStateException("原版 ghost 纹理重复注册: " + resourcePath);
            }
            replacement.put(resourcePath, sprite);
        }
        sprites = replacement;
        blockAtlas = map;
    }

    /**
     * 返回本轮成功加载并上传的原图 icon；失败或图集身份变化时抛出异常。
     *
     * @throws IllegalArgumentException key 超出固定白名单，包括省略域名、char.png 或任意外部资源
     * @throws IllegalStateException    尚未注册、未完成 stitch、资源读取／解码失败或图集注册身份改变
     */
    public static IIcon icon(String resourcePath) {
        if (!RESOURCE_PATHS.contains(resourcePath)) {
            throw new IllegalArgumentException("未列入原版 ghost 纹理白名单: " + resourcePath);
        }
        PngSprite sprite = sprites.get(resourcePath);
        if (sprite == null || blockAtlas == null) {
            throw new IllegalStateException("原版 ghost 纹理尚未注册: " + resourcePath);
        }
        if (sprite.loadFailure != null) {
            throw new IllegalStateException("原版 ghost 纹理加载失败: " + resourcePath, sprite.loadFailure);
        }
        if (!sprite.loaded || blockAtlas.getTextureExtry(sprite.getIconName()) != sprite
            || blockAtlas.getAtlasSprite(sprite.getIconName()) != sprite) {
            throw new IllegalStateException("原版 ghost 纹理尚未完成本轮图集拼接: " + resourcePath);
        }
        return sprite.sourceIcon;
    }

    private static BufferedImage readImage(IResourceManager manager, ResourceLocation source) throws IOException {
        byte[] encoded;
        try (InputStream input = manager.getResource(source)
            .getInputStream(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (count > MAX_PNG_BYTES - bytes.size()) {
                    throw new IllegalArgumentException("原版 ghost PNG 输入超过上限: " + source);
                }
                bytes.write(buffer, 0, count);
            }
            encoded = bytes.toByteArray();
        }
        // PNG reader 在像素分配前检查头部尺寸，缓存归独立内存流。
        ImageReader reader = ImageIO.getImageReadersByFormatName("png")
            .next();
        try (MemoryCacheImageInputStream input = new MemoryCacheImageInputStream(new ByteArrayInputStream(encoded))) {
            reader.setInput(input, true, true);
            int width = reader.getWidth(0);
            int height = reader.getHeight(0);
            if (width <= 0 || height <= 0 || width > MAX_IMAGE_SIDE || height > MAX_IMAGE_SIDE) {
                throw new IllegalArgumentException("原版 ghost PNG 尺寸超出 1.." + MAX_IMAGE_SIDE + ": " + source);
            }
            return reader.read(0);
        } finally {
            reader.dispose();
        }
    }

    private static final class PngSprite extends TextureAtlasSprite {

        private final ResourceLocation source;
        private final IIcon sourceIcon = new SourceIcon(this);
        private int sourceWidth;
        private int sourceHeight;
        private float sourceMaxU;
        private float sourceMaxV;
        private boolean loaded;
        private Exception loadFailure;

        private PngSprite(String spriteName, ResourceLocation source) {
            super(spriteName);
            this.source = source;
        }

        @Override
        public boolean hasCustomLoader(IResourceManager manager, ResourceLocation location) {
            return true;
        }

        @Override
        public boolean load(IResourceManager manager, ResourceLocation location) {
            loaded = false;
            loadFailure = null;
            clearFramesTextureData();
            try {
                BufferedImage image = readImage(manager, source);
                sourceWidth = image.getWidth();
                sourceHeight = image.getHeight();
                int side = Math.max(16, MathHelper.roundUpToPowerOfTwo(Math.max(sourceWidth, sourceHeight)));
                int[] pixels = new int[side * side];
                image.getRGB(0, 0, sourceWidth, sourceHeight, pixels, 0, side);
                // 补边延展边缘 ARGB，使 mipmap 保持边缘颜色与透明度，原图像素完整保留。
                for (int y = 0; y < sourceHeight; y++) {
                    Arrays.fill(pixels, y * side + sourceWidth, (y + 1) * side, pixels[y * side + sourceWidth - 1]);
                }
                for (int y = sourceHeight; y < side; y++) {
                    System.arraycopy(pixels, (sourceHeight - 1) * side, pixels, y * side, side);
                }
                setIconWidth(side);
                setIconHeight(side);
                framesTextureData.add(new int[][] { pixels });
                loaded = true;
                // Forge 1.7.10 的实际 TextureMap 分支：false 才加入 stitch；其 Sprite Javadoc 写反。
                return false;
            } catch (IOException failure) {
                loadFailure = failure;
                FMLClientHandler.instance()
                    .trackMissingTexture(source);
            } catch (RuntimeException failure) {
                loadFailure = failure;
                FMLClientHandler.instance()
                    .trackBrokenTexture(source, failure.toString());
            }
            // true 使 TextureMap 跳过此 sprite；icon() 按 loadFailure 报错，保留原始失败原因。
            return true;
        }

        @Override
        public void generateMipmaps(int levels) {
            if (getFrameCount() != 0) {
                // TextureUtil 会索引到 levels；基础帧必须先预留所有 mip 层，再交原版生成。
                framesTextureData.set(0, Arrays.copyOf(getFrameTextureData(0), levels + 1));
            }
            super.generateMipmaps(levels);
        }

        @Override
        public void initSprite(int atlasWidth, int atlasHeight, int x, int y, boolean rotated) {
            super.initSprite(atlasWidth, atlasHeight, x, y, rotated);
            sourceMaxU = super.getMaxU() - (getIconWidth() - sourceWidth) / (float) atlasWidth;
            sourceMaxV = super.getMaxV() - (getIconHeight() - sourceHeight) / (float) atlasHeight;
        }
    }

    /** sprite 负责方形物理存储；此视图只向模型暴露原 PNG 的矩形尺寸及范围。 */
    private static final class SourceIcon implements IIcon {

        private final PngSprite sprite;

        private SourceIcon(PngSprite sprite) {
            this.sprite = sprite;
        }

        @Override
        public int getIconWidth() {
            return sprite.sourceWidth;
        }

        @Override
        public int getIconHeight() {
            return sprite.sourceHeight;
        }

        @Override
        public float getMinU() {
            return sprite.getMinU();
        }

        @Override
        public float getMaxU() {
            return sprite.sourceMaxU;
        }

        @Override
        public float getInterpolatedU(double value) {
            return getMinU() + (getMaxU() - getMinU()) * (float) (value / 16.0);
        }

        @Override
        public float getMinV() {
            return sprite.getMinV();
        }

        @Override
        public float getMaxV() {
            return sprite.sourceMaxV;
        }

        @Override
        public float getInterpolatedV(double value) {
            return getMinV() + (getMaxV() - getMinV()) * (float) (value / 16.0);
        }

        @Override
        public String getIconName() {
            return sprite.getIconName();
        }
    }
}
