package dev.tearsmilk.alfheim.block;

import dev.tearsmilk.alfheim.physics.PhysicsWorld;
import java.util.UUID;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Interaction;
import org.joml.Quaternionf;

/** Один физблок: тело Jolt + BlockDisplay (картинка) + Interaction (хитбокс). */
public final class PhysBlock {
    final int id;
    final PhysicsWorld pw;
    final BlockData data;
    final PhysMaterial mat;
    int body = -1;
    BlockDisplay display;
    Interaction hitbox;

    /** Центр тела (блоки). */
    double x, y, z;
    final Quaternionf rot = new Quaternionf();
    /** Скорость (блоки/с) на прошлом тике — для ударов. */
    float vx, vy, vz;
    float pvx, pvy, pvz;

    double sentX = Double.NaN, sentY, sentZ;
    final Quaternionf sentRot = new Quaternionf();
    boolean parked;
    boolean waiting;
    /** Тело реально деактивировано нами (parked/waiting); скорости сохранены в f*. */
    boolean frozenBody;
    float fvx, fvy, fvz, fwx, fwy, fwz;
    /** Физблок получен из блока мира (convert), а не создан командой. */
    boolean fromWorld;
    /** Кто последним бросил/ударил блок (для источника урона и самоповреждения). */
    UUID lastToucher;
    long lastTouch = Long.MIN_VALUE / 2;
    boolean asleep;
    UUID holder;
    long lastImpact;
    long lastHit;
    long born;

    PhysBlock(int id, PhysicsWorld pw, BlockData data) {
        this.id = id;
        this.pw = pw;
        this.data = data;
        this.mat = PhysMaterial.of(data.getMaterial());
    }

    public BlockData data() { return data; }
    public double x() { return x; }
    public double y() { return y; }
    public double z() { return z; }
    public float speed() { return (float) Math.sqrt(vx * vx + vy * vy + vz * vz); }
    public boolean held() { return holder != null; }
    public long lastHitTick() { return lastHit; }
    /** Id тела Jolt (-1, если тело удалено). */
    public int bodyId() { return body; }
    public boolean alive() { return body >= 0; }
    public PhysicsWorld physicsWorld() { return pw; }
    public org.bukkit.World world() { return pw.world; }
    public float mass() { return mat.mass(); }
    /** Тело заморожено (далеко от игроков или ждёт коллизию мира). */
    public boolean frozen() { return parked || waiting; }
}
