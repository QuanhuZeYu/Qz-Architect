package club.heiqi.qz_architect.client;

import net.minecraft.client.settings.KeyBinding;
import org.lwjgl.input.Keyboard;

/** 输入名称适配：UILib 没有 Minecraft 绑定端口，鼠标沿用 key.mouseButton 的本地化口径。 */
public final class ClientKeyNames {
    private ClientKeyNames() {}

    public static String name(KeyBinding binding) {
        int code = binding == null ? 0 : binding.getKeyCode();
        if (code == 0) return ClientFeedback.describe("qz_architect.hud.key_unbound");
        if (code < 0) return ClientFeedback.describe("key.mouseButton", Integer.valueOf(Math.addExact(code, 101)));
        String name = Keyboard.getKeyName(code);
        return name == null ? ClientFeedback.describe("qz_architect.hud.key_unbound") : name;
    }
}
