/*
 * ColAndreas 移植冒烟测试（filterscript）
 * ---------------------------------------------------------------------------
 * 依赖 tests/colandreas/make_cadb.py 生成的合成碰撞库
 * （1 个模型 3000：盒体中心 (0,0,495)、半长 (200,200,5)，顶面 z=500），
 * 部署到 scriptfiles/colandreas/ColAndreas.cadb 后启用本脚本即可。
 *
 * 流程：加载数据库 → CA_Init 建地图 → 射线命中/未命中 → 包围盒 →
 *       欧拉角/四元数互转 → 法线/反射 → 动态对象增删。
 * 任何一步失败打印 [FAIL]，成功打印 [PASS]，最后汇总计数。
 *
 * 注意：真实 GTA 地图数据受版权限制不随包分发，本测试只验证插件链路本身。
 */

#include <open.mp>
#include <colandreas>

#define TEST_MODEL 3000
#define TEST_TOP_Z 500.0

new g_fail = 0;

stock Check(bool:ok, const name[])
{
    if (ok)
    {
        printf("[PASS] %s", name);
    }
    else
    {
        printf("[FAIL] %s", name);
        g_fail++;
    }
}

public OnFilterScriptInit()
{
    print(" ");
    print("========== ColAndreas smoke test ==========");

    // 1) 初始化地图（数据库已在插件 Load 时读入）
    Check(CA_Init() == 1, "CA_Init 返回 1");

    // 2) 从上方垂直向下射线，应命中模型 3000 的盒体顶面 z=500
    new Float:x, Float:y, Float:z;
    new model = CA_RayCastLine(0.0, 0.0, 600.0, 0.0, 0.0, 400.0, x, y, z);
    Check(model == TEST_MODEL, "CA_RayCastLine 命中模型 3000");
    Check(z > TEST_TOP_Z - 0.5 && z < TEST_TOP_Z + 0.5, "CA_RayCastLine 命中高度 z≈500");
    Check(floatabs(x) < 0.5 && floatabs(y) < 0.5, "CA_RayCastLine 命中点 x/y≈0");

    // 3) 顶面上方水平射线，应不命中
    new miss = CA_RayCastLine(0.0, 0.0, 600.0, 2000.0, 0.0, 600.0, x, y, z);
    Check(miss == 0, "CA_RayCastLine 上方水平射线不命中");

    // 4) 模型包围盒：min≈(-200,-200,490)，max≈(200,200,500)
    new Float:minx, Float:miny, Float:minz, Float:maxx, Float:maxy, Float:maxz;
    Check(CA_GetModelBoundingBox(TEST_MODEL, minx, miny, minz, maxx, maxy, maxz) == 1,
        "CA_GetModelBoundingBox 返回成功");
    Check(minz > 489.0 && minz < 491.0 && maxz > 499.0 && maxz < 501.0,
        "包围盒 z 范围 ≈[490,500]");
    Check(minx < -199.0 && maxx > 199.0, "包围盒 x 范围 ≈[-200,200]");

    // 5) 欧拉角 -> 四元数 -> 欧拉角。绕 X 轴可精确还原；
    //    Z 轴上游 QuatToEuler 取反（GTA 欧拉角手性约定），这里只验证 X。
    new Float:qx, Float:qy, Float:qz, Float:qw;
    new Float:ex, Float:ey, Float:ez;
    Check(CA_EulerToQuat(30.0, 0.0, 0.0, qx, qy, qz, qw) == 1, "CA_EulerToQuat 返回 1");
    Check(CA_QuatToEuler(qx, qy, qz, qw, ex, ey, ez) == 1, "CA_QuatToEuler 返回 1");
    Check(floatabs(ex - 30.0) < 1.0, "欧拉角 X 还原 ≈30°");

    // 6) 法线射线：顶面法线应朝 +Z
    new Float:nx, Float:ny, Float:nz;
    model = CA_RayCastLineNormal(0.0, 0.0, 600.0, 0.0, 0.0, 400.0, x, y, z, nx, ny, nz);
    Check(model == TEST_MODEL, "CA_RayCastLineNormal 命中模型 3000");
    Check(nz > 0.9, "命中法线朝向 +Z");

    // 7) 接触检测：与地图上同一位置的盒体重叠，应返回 1
    Check(CA_ContactTest(TEST_MODEL, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0) == 1,
        "CA_ContactTest 命中地图对象");

    // 8) 动态对象：在 (500,0,0) 建对象 -> 射线命中 -> 移走 -> 射线不命中 -> 删除
    new obj = CA_CreateObject(TEST_MODEL, 500.0, 0.0, 0.0, 0.0, 0.0, 0.0, true);
    Check(obj >= 0, "CA_CreateObject 返回有效索引");
    Check(CA_IsValidObject(obj) == 1, "CA_IsValidObject 返回 1");

    model = CA_RayCastLine(500.0, 0.0, 600.0, 500.0, 0.0, 400.0, x, y, z);
    Check(model == TEST_MODEL, "动态对象可被射线命中");

    Check(CA_SetObjectPos(obj, 900.0, 0.0, 0.0) == 1, "CA_SetObjectPos 返回 1");
    model = CA_RayCastLine(500.0, 0.0, 600.0, 500.0, 0.0, 400.0, x, y, z);
    Check(model == 0, "移走后的动态对象不再被命中");

    Check(CA_DestroyObject(obj) == 1, "CA_DestroyObject 返回 1");
    Check(CA_IsValidObject(obj) == 0, "删除后 CA_IsValidObject 返回 0");

    // 9) 多射线接口至少不崩、返回条数合理
    new Float:rx[8], Float:ry[8], Float:rz[8], Float:rd[8], ids[8];
    // 沿 y=0、z=495 水平穿过盒体（x=-500 -> +500），应命中两侧
    new n = CA_RayCastMultiLine(-500.0, 0.0, 495.0, 500.0, 0.0, 495.0, rx, ry, rz, rd, ids, sizeof rx);
    Check(n >= 1 && n <= 8, "CA_RayCastMultiLine 返回有效条数");

    printf("========== 结果: %s（失败 %d 项）==========",
        g_fail == 0 ? "全部通过" : "存在失败", g_fail);
    return 1;
}
