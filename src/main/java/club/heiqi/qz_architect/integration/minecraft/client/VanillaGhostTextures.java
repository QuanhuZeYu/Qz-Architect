package club.heiqi.qz_architect.integration.minecraft.client;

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

import cpw.mods.fml.client.FMLClientHandler;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.IIcon;
import net.minecraft.util.MathHelper;
import net.minecraft.util.ResourceLocation;

/**
 * 将原版方块模型使用的有限组实体 PNG 拼入方块图集，供同一 atlas 的 ghost mesh 使用。
 *
 * <p>客户端在每次方块 {@code TextureStitchEvent.Pre} 中恰好调用一次 {@link #register(TextureMap)}；
 * 它替换本轮全部 sprite，不保留旧图集或像素缓存。只有完成本轮 stitch 后才可查询 {@link #icon(String)}。
 * 模型与 mesh 缓存须随标准 stitch 事件失效，不能跨重载保存返回的 icon 或其 UV。全部调用遵循客户端
 * 资源加载／渲染线程的顺序，不提供跨线程访问。资源由当前 {@code IResourceManager} 解析，资源包覆盖与重载
 * 均走正常加载流程；不复制资产，不拼接相对跳转路径，也不下载玩家皮肤。</p>
 *
 * <p>key 必须是白名单内的完整 {@code minecraft:textures/...png}。icon 的宽高为本轮 PNG 的实际宽高，
 * {@code getInterpolatedU/V(0..16)} 对应整张原 PNG；模型自身负责把其面 UV 归一化到该范围。PNG 作为
 * 静态整图读取，保留 ARGB，不使用方块动画或额外 mipmap 元数据。原图可为矩形或非二次幂尺寸；内部补边
 * 为方形二次幂 sprite，以免 1.7.10 Stitcher 旋转矩形后与不旋转像素的标准上传错位。返回的 icon 不暴露
 * 补边区域。输入至多 32 MiB、原图每边为 1..2048 像素，超限明确加载失败。mipmap 生成、stitch、
 * 上传及上传后释放帧数据仍由标准 TextureMap 流程处理；图集容量不足仍由标准 stitch 过程报错。</p>
 */
@SideOnly(Side.CLIENT)
public final class VanillaGhostTextures {
    // 解码前限尺寸与输入长度；每张内部底层像素至多 2048²，拒绝超限而不静默缩放或替换为 missingno。
    private static final int MAX_IMAGE_SIDE = 2048;
    private static final int MAX_PNG_BYTES = 32 * 1024 * 1024;
    private static final String SPRITE_PREFIX = "qz_architect:ghost/vanilla/";
    private static final Set<String> RESOURCE_PATHS = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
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

    private VanillaGhostTextures() { }

    /**
     * 在方块图集 Pre 中注册本轮的新 sprite；物品图集调用无操作。
     *
     * <p>TextureMap 在每次 Pre 前清空注册表。Forge 的 setTextureEntry 已存在时返回 false，
     * 并不会覆盖，因此同一轮重复注册或命名冲突明确失败。</p>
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
     * 获取已成功加载并上传到本轮方块图集的整图 icon，绝不返回 missingno。
     *
     * @throws IllegalArgumentException key 不在固定白名单内，包括省略域名、char.png 或任意外部资源
     * @throws IllegalStateException 尚未注册、未完成 stitch、资源读取／解码失败或图集注册身份改变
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
        try (InputStream input = manager.getResource(source).getInputStream();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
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
        // 固定使用 PNG reader，在分配像素前检查头部尺寸；内存流不改变 ImageIO 全局缓存设置。
        ImageReader reader = ImageIO.getImageReadersByFormatName("png").next();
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
                // 延展边缘 ARGB，防止 mipmap 在补边处混入背景；原图所有像素及 alpha 不变。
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
                FMLClientHandler.instance().trackMissingTexture(source);
            } catch (RuntimeException failure) {
                loadFailure = failure;
                FMLClientHandler.instance().trackBrokenTexture(source, failure.toString());
            }
            // true 让 TextureMap 跳过此 sprite；即使随后 copyFrom(missingno)，icon() 仍明确拒绝它。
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
        public int getIconWidth() { return sprite.sourceWidth; }

        @Override
        public int getIconHeight() { return sprite.sourceHeight; }

        @Override
        public float getMinU() { return sprite.getMinU(); }

        @Override
        public float getMaxU() { return sprite.sourceMaxU; }

        @Override
        public float getInterpolatedU(double value) {
            return getMinU() + (getMaxU() - getMinU()) * (float) (value / 16.0);
        }

        @Override
        public float getMinV() { return sprite.getMinV(); }

        @Override
        public float getMaxV() { return sprite.sourceMaxV; }

        @Override
        public float getInterpolatedV(double value) {
            return getMinV() + (getMaxV() - getMinV()) * (float) (value / 16.0);
        }

        @Override
        public String getIconName() { return sprite.getIconName(); }
    }
}
