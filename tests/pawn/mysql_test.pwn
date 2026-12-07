/*
 * omp-MySQL 冒烟测试（filterscript）
 * ---------------------------------------------------------------------------
 * 放到 filterscripts/ 并在 config.json 的 pawn.side_scripts 里启用即可。
 * 流程：连接（强制 TLS）→ 建表 → 批量插入 → 读取并打印 → 删表 → 断开。
 * 任何一步失败都会通过 OnQueryError 或直接 print 输出 [FAIL]。
 */

#include <open.mp>
#include <omp-mysql>

#define DB_HOST     "mysql6.sqlpub.com"
#define DB_PORT     (3311)
#define DB_USER     "openmp"
#define DB_PASS     "6JrWVcnxJ7Ra79BW"
#define DB_NAME     "openmpserver"

#define TEST_TABLE  "omp_mysql_smoke"

#pragma tabsize 4

new MySQL:gDB = MYSQL_INVALID_HANDLE;

forward OnQueryError(errorid, const error[], const callback[], const query[], MySQL:handle);
forward OnTableReady();
forward OnRowsInserted();
forward OnRowsRead();
forward OnTableDropped();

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

    gDB = mysql_connect(DB_HOST, DB_USER, DB_PASS, DB_NAME, cfg);
    if (gDB == MYSQL_INVALID_HANDLE)
    {
        new err[256];
        mysql_error(err);
        printf("[FAIL] mysql_connect: errno=%d error=%s", mysql_errno(), err);
        return 1;
    }

    new ver[64], cipher[64];
    mysql_version(ver);
    mysql_get_tls_cipher(cipher, sizeof cipher, gDB);
    printf("[ok] 已连接: client=%s tls=%d cipher=%s",
        ver, _:mysql_is_tls_enabled(gDB), cipher);

    mysql_execute(gDB,
        "CREATE TABLE IF NOT EXISTS omp_mysql_smoke (id INT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(64) NOT NULL, score INT NOT NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)",
        "OnTableReady");
    return 1;
}

public OnFilterScriptExit()
{
    if (gDB != MYSQL_INVALID_HANDLE)
    {
        mysql_close(gDB);
        gDB = MYSQL_INVALID_HANDLE;
        print("[ok] 连接已关闭");
    }
    return 1;
}

public OnTableReady()
{
    new rows = mysql_rs_affected_rows();
    printf("[ok] 建表完成 (affected=%d)", rows);
    mysql_execute(gDB,
        "INSERT INTO omp_mysql_smoke (name, score) VALUES ('alpha', 10), ('beta', 20), ('gamma', 30)",
        "OnRowsInserted");
    return 1;
}

public OnRowsInserted()
{
    new rows = mysql_rs_affected_rows();
    new id = mysql_rs_insert_id();
    printf("[ok] 插入 %d 行 (last insert id=%d)", rows, id);
    if (rows != 3)
    {
        print("[FAIL] 期望插入 3 行");
    }
    mysql_execute(gDB,
        "SELECT id, name, score FROM omp_mysql_smoke ORDER BY id",
        "OnRowsRead");
    return 1;
}

public OnRowsRead()
{
    new rows;
    mysql_rs_row_count(rows);
    printf("[ok] 查询返回 %d 行", rows);

    new id, score, name[64];
    for (new r = 0; r < rows; r++)
    {
        mysql_rs_get_int(r, 0, id);
        mysql_rs_get_string(r, 1, name, sizeof name);
        mysql_rs_get_int(r, 2, score);
        printf("    row %d: id=%d name=%s score=%d", r, id, name, score);
    }

    if (rows == 3)
    {
        print("[PASS] 读回 3 行，数据链路正常");
    }
    else
    {
        print("[FAIL] 行数不为 3");
    }

    mysql_execute(gDB, "DROP TABLE IF EXISTS omp_mysql_smoke", "OnTableDropped");
    return 1;
}

public OnTableDropped()
{
    print("========== smoke test 结束 ==========");
    return 1;
}

public OnQueryError(errorid, const error[], const callback[], const query[], MySQL:handle)
{
    printf("[FAIL] 查询出错 errno=%d callback=%s error=%s query=%s",
        errorid, callback, error, query);
    return 1;
}
