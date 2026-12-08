#!/usr/bin/env python3
"""生成一个最小可用的 ColAndreas 碰撞数据库（cadf v2），用于移植冒烟测试。

真正的 ColAndreas.cadb 由上游 Windows 版 Wizard 从 GTA:SA 地图数据生成
（受版权限制，不能随资源包分发）。这里造一个只含一个盒子的合成库，
让插件的数据读取 → Bullet 碰撞体构建 → 射线检测整条链路都能被验证。

文件格式（见上游 src/ColAndreasDatabaseReader.h）：
  char[4]  "cadf"
  uint16   fileVersion = 2
  uint16   ModelCount
  uint32   IPLCount
  ModelCount × {
      uint16 modelid, uint16 sphereCount, uint16 boxCount, uint16 faceCount
      sphereCount × 4 float (offset xyz, radius)
      boxCount    × 6 float (center xyz, half-size xyz)
      faceCount   × 9 float (A xyz, B xyz, C xyz)
  }
  IPLCount × { uint16 modelid, 3 float position, 4 float quaternion }

本脚本生成的盒子：模型 3000，中心 (0,0,495)，半径 (200,200,5)
→ 顶面在 z=500，x/y 覆盖 -200..200，便于射线从 600 打到 400 命中 z≈500。

用法: python3 tests/colandreas/make_cadb.py [输出路径]
默认: tests/colandreas/ColAndreas.cadb
"""
import struct
import sys
import os

MODEL_ID = 3000
BOX_CENTER = (0.0, 0.0, 495.0)
BOX_HALF = (200.0, 200.0, 5.0)
PLACEMENT = (0.0, 0.0, 0.0)
QUAT = (0.0, 0.0, 0.0, 1.0)


def build(model_id: int = MODEL_ID) -> bytes:
    out = bytearray()
    out += b"cadf"
    out += struct.pack("<H", 2)          # CA_DATABASE_VERSION
    out += struct.pack("<H", 1)          # ModelCount
    out += struct.pack("<I", 1)          # IPLCount
    # 模型：无球、1 个盒子、无三角面
    out += struct.pack("<HHHH", model_id, 0, 1, 0)
    out += struct.pack("<6f", *BOX_CENTER, *BOX_HALF)
    # 摆放：放在原点，单位四元数
    out += struct.pack("<H", model_id)
    out += struct.pack("<3f", *PLACEMENT)
    out += struct.pack("<4f", *QUAT)
    return bytes(out)


def main() -> int:
    here = os.path.dirname(os.path.abspath(__file__))
    dst = sys.argv[1] if len(sys.argv) > 1 else os.path.join(here, "ColAndreas.cadb")
    data = build()
    with open(dst, "wb") as f:
        f.write(data)
    print("已生成 %s（%d B）：模型 %d，盒子中心 %s 半径 %s，顶面 z=%.1f"
          % (dst, len(data), MODEL_ID, BOX_CENTER, BOX_HALF,
             BOX_CENTER[2] + BOX_HALF[2]))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
