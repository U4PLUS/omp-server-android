package com.openmp.app

/**
 * 首次启动 / 声明版本更新时展示的免责声明。
 * 修改内容时把 VERSION 加一，已同意的用户会再次看到弹窗。
 */
object Disclaimer {
    const val VERSION = 3

    fun text(lang: String): String = if (lang == "zh") ZH else EN

    private val ZH = """
OMP Server 免责声明（版本 3）

一、非官方声明
本项目（OMP Server，以下简称“本项目”）由个人开发者独立开发，与 Rockstar Games、Take-Two Interactive、open.mp 官方及其关联方不存在任何隶属、授权、合作或认可关系。本项目不是官方产品，也未获得上述任何一方的背书。

二、开源与上游
本项目完全开源，源代码公开于：
主仓库（APP 源码）：https://github.com/U4PLUS/omp-server-android
附加组件仓库（插件/组件/资源包 Release）：https://github.com/U4PLUS/omp-server-android-addons
服务器内核基于 open.mp（MPL-2.0），Android 适配 fork：https://github.com/U4PLUS/open.mp
上游仓库：https://github.com/openmultiplayer/open.mp
你可以自由查阅、审计、修改与再分发本项目代码，但须遵守相应开源许可证。

三、无游戏资源
本项目不附带、不提供、不分发任何游戏本体、地图、模型、音频或其他受版权保护的素材。使用前请自行通过合法途径取得《Grand Theft Auto: San Andreas》及所需资源。因使用非正版资源产生的任何后果由使用者自负。

四、无承诺与担保
本项目按“现状”（AS IS）提供，不附带任何明示或暗示的担保，包括但不限于适销性、特定用途适用性、稳定性、安全性、无错误或不侵权。作者不对本项目的可用性、连续性、兼容性作出任何承诺。

五、风险自负
使用本项目（包括但不限于架设与运行服务器、开启 MCP / FTP / FRP、安装第三方插件或组件、执行任何 Pawn 脚本）所产生的一切风险与后果，均由使用者自行承担。因使用或无法使用本项目而导致的任何直接或间接损失——包括但不限于数据丢失、设备损坏、服务中断、账号封禁、收益损失、法律纠纷——作者不承担任何责任。

六、无隐藏后台程序
本项目不包含任何隐藏的后台程序、遥测、统计或数据回传。服务器、MCP、FTP、FRP 等所有网络服务均由使用者主动开启，监听地址、端口、访问密钥与穿透规则由使用者自行配置与管理。请勿将管理接口暴露于不可信网络。

七、合规使用
使用者应遵守所在国家或地区的法律法规、网络服务提供商条款以及游戏平台规则。因违规使用（包括但不限于侵犯版权、未经授权访问、破坏计算机信息系统）产生的一切责任，由使用者自行承担。

八、第三方资源与版权
资源页提供的插件、组件、Pawn 库与头文件来自各自的上游项目，版权归原作者所有，按其各自的开源许可证（如 GPL-3.0、MPL-2.0、MIT 等）分发。本项目仅做移植、打包与索引，不对其内容主张任何权利，也不对第三方资源的功能、安全或合法性作出保证。
第三方资源可能包含或需要游戏衍生数据（例如地图碰撞库、高度图等），这类数据不在本项目中分发，请自行通过合法途径取得。若你是权利人并认为某项资源侵犯了你的权益，请通过项目仓库联系我们，我们会核实并下架相关资源。

九、同意
继续使用即表示你已阅读、理解并同意本声明全部内容。如不同意，请选择“退出”并停止使用本项目。

声明版本：3
""".trimIndent()

    private val EN = """
OMP Server Disclaimer (Version 3)

1. Unofficial project
This project ("OMP Server") is developed independently by an individual and is not affiliated with, authorized, endorsed or sponsored by Rockstar Games, Take-Two Interactive, the open.mp team, or any of their affiliates. It is not an official product.

2. Open source and upstream
This project is fully open source:
Main repository (Android app source): https://github.com/U4PLUS/omp-server-android
Add-ons repository (plugin/component source and packages Release): https://github.com/U4PLUS/omp-server-android-addons
The server core is based on open.mp (MPL-2.0), Android fork: https://github.com/U4PLUS/open.mp
Upstream: https://github.com/openmultiplayer/open.mp
You may inspect, audit, modify and redistribute the code under the applicable open-source licenses.

3. No game assets
This project does not include or distribute any game client, maps, models, audio or other copyrighted assets. You must obtain Grand Theft Auto: San Andreas and any required assets through lawful means. You are solely responsible for the consequences of using non-genuine assets.

4. No warranty
This project is provided "AS IS", without any express or implied warranty, including but not limited to merchantability, fitness for a particular purpose, stability, security, absence of errors or non-infringement. The author makes no commitment regarding availability, continuity or compatibility.

5. Use at your own risk
All risks and consequences arising from the use of this project (including but not limited to running a server, enabling MCP / FTP / FRP, installing third-party plugins or components, and executing any Pawn scripts) are borne solely by the user. The author shall not be liable for any direct or indirect loss, including data loss, device damage, service interruption, account bans, loss of revenue or legal disputes.

6. No hidden background programs
This project contains no hidden background programs, telemetry, analytics or data uploads. The server, MCP, FTP and FRP services are all started by the user; listening addresses, ports, credentials and tunnel rules are configured and managed by the user. Do not expose management interfaces to untrusted networks.

7. Lawful use
You must comply with the laws and regulations of your jurisdiction, your network provider's terms and the rules of the game platform. You are solely responsible for any liability arising from misuse, including copyright infringement, unauthorized access or disruption of computer systems.

8. Third-party resources and copyright
The plugins, components, Pawn libraries and headers offered on the resources page come from their respective upstream projects. Copyright remains with the original authors, and they are distributed under their own open-source licenses (e.g. GPL-3.0, MPL-2.0, MIT). This project only ports, packages and indexes them, claims no rights over their content, and makes no guarantee about their functionality, safety or legality.
Third-party resources may include or require game-derived data (such as map collision databases or heightmaps). Such data is not distributed by this project; obtain it through lawful means. If you are a rights holder and believe a resource infringes your rights, contact us through the project repository and we will review and remove it.

9. Consent
By continuing to use this project you confirm that you have read, understood and agreed to this disclaimer in full. If you do not agree, choose "Exit" and stop using the project.

Disclaimer version: 3
""".trimIndent()
}
