/*
 * omp-MySQL 冒烟测试（filterscript）
 * ---------------------------------------------------------------------------
 * 放到 filterscripts/ 并在 config.json 的 pawn.side_scripts 里启用即可。
 * 流程：连接（强制 TLS）→ 删旧表 → 建表 → 插入 → 查询校验 → 关闭。
 * 全程使用同步接口 mysql_execute_sync，结果确定、便于判定。
 * 任何一步失败都会打印 [FAIL]，成功打印 [PASS]。
 *
 * 注意：
 *  - 每次启动都先 DROP 再 CREATE，行数判定不受上一轮遗留数据影响。
 *  - 文件内含测试库明文凭据，仅供测试环境使用，勿用于生产。
 *  - 同步接口会阻塞服务器主线程，仅供测试；正式代码请用 mysql_execute 异步接口。
 */

#include <open.mp>
#include <omp-mysql>

#define DB_HOST     "mysql6.sqlpub.com"
#define DB_PORT     (3311)
#define DB_USER     "openmp"
#define DB_PASS     "6JrWVcnxJ7Ra79BW"
#define DB_NAME     "openmpserver"

#pragma tabsize 4

public OnFilterScriptInit()
{
    print(" ");
    print("========== omp-MySQL smoke test ==========");

    new MySQLConfig:cfg = mysql_config_create();
    if (cfg == MYSQL_INVALID_OPTIONS)
    {
        print("[FAIL] mysql_config_create() 返回无效选项集");
        return 1;
    }

    mysql_config_set(cfg, SERVER_PORT, DB_PORT);
    mysql_config_set(cfg, CONNECT_TIMEOUT, 10);
    mysql_config_set(cfg, SSL_MODE, SSL_MODE_REQUIRED);

    new MySQL:db = mysql_connect(DB_HOST, DB_USER, DB_PASS, DB_NAME, cfg);
    if (db == MYSQL_INVALID_HANDLE)
    {
        new err[256];
        mysql_error(err);
        printf("[FAIL] mysql_connect: errno=%d error=%s", mysql_errno(), err);
        return 1;
    }

    new ver[64], cipher[64];
    mysql_version(ver);
    mysql_get_tls_cipher(cipher, sizeof cipher, db);
    printf("[ok] 已连接: client=%s tls=%d cipher=%s",
        ver, _:mysql_is_tls_enabled(db), cipher);

    // DDL 也用 use_cache=true 取句柄，便于统一判定成功/失败（false 时句柄恒为 0）
    new ResultSet:drop = mysql_execute_sync(db, "DROP TABLE IF EXISTS omp_mysql_smoke");
    if (drop == MYSQL_INVALID_CACHE)
    {
        printf("[FAIL] 清理旧表失败 errno=%d", mysql_errno());
        mysql_close(db);
        return 1;
    }
    else
    {
        mysql_rs_release(drop);
    }
    print("[ok] 已清理旧表");

    new ResultSet:ddl = mysql_execute_sync(db,
        "CREATE TABLE omp_mysql_smoke (id INT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(64) NOT NULL, score INT NOT NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
    if (ddl == MYSQL_INVALID_CACHE)
    {
        printf("[FAIL] 建表失败 errno=%d", mysql_errno());
        mysql_close(db);
        return 1;
    }
    mysql_rs_release(ddl);
    print("[ok] 建表完成");

    new ResultSet:ins = mysql_execute_sync(db,
        "INSERT INTO omp_mysql_smoke (name, score) VALUES ('alpha', 10), ('beta', 20), ('gamma', 30)");
    if (ins == MYSQL_INVALID_CACHE)
    {
        printf("[FAIL] 插入失败 errno=%d", mysql_errno());
        mysql_close(db);
        return 1;
    }
    mysql_rs_release(ins);
    print("[ok] 插入 3 行");

    new ResultSet:rs = mysql_execute_sync(db,
        "SELECT id, name, score FROM omp_mysql_smoke ORDER BY id");
    if (rs == MYSQL_INVALID_CACHE)
    {
        printf("[FAIL] 查询失败 errno=%d", mysql_errno());
        mysql_close(db);
        return 1;
    }

    new rows, id, score, name[64];
    mysql_rs_row_count(rows);
    printf("[ok] 查询返回 %d 行", rows);

    for (new r = 0; r < rows; r++)
    {
        mysql_rs_get_int(r, 0, id);
        mysql_rs_get_string(r, 1, name, sizeof name);
        mysql_rs_get_int(r, 2, score);
        printf("    row %d: id=%d name=%s score=%d", r, id, name, score);
    }

    mysql_rs_release(rs);

    if (rows == 3)
    {
        print("[PASS] 读回 3 行，数据链路正常");
    }
    else
    {
        print("[FAIL] 行数不为 3");
    }

    mysql_close(db);
    print("========== smoke test 结束 ==========");
    return 1;
}
