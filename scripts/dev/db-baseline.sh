#!/usr/bin/env bash
# 开发库"回基线"：开工前记下每张业务表的最大主键与行数，收尾时只删"比基线多"的行。
#
# 用法:
#   bash scripts/dev/db-baseline.sh snapshot <基线文件>            # 开工前：每张表一行（表名 / 主键列 / 最大主键 / 行数）
#   bash scripts/dev/db-baseline.sh plan <基线文件>               # 收尾先看：只读，列出哪些表比基线多、会删多少行
#   bash scripts/dev/db-baseline.sh restore <基线文件> --yes      # 确认后再删：只动 plan 列出的表，条件恒为"主键 > 基线最大值"
#
# 为什么要有这个脚本：回基线清理曾被凭记忆重写的临时脚本坑过——把基线文件里的"行数"当成"最大主键"，
# 按"主键 > 行数"删掉了 21 张表的真实数据（权限 / 角色权限 / 用户 / 数字员工…），靠 binlog 才还原回来。
# 所以这里：① 基线文件自带主键列名，restore 时再与 information_schema 核对，不靠记忆；
#          ② 只动"行数或最大主键与基线不一致"的表；③ restore 之前必须先看过 plan，且要带 --yes；
#          ④ 非数字主键的表只报告不自动删；⑤ 删完逐表复核，仍不一致的明确报出来，不做别的尝试。
#
# 连接（与其它冒烟脚本一致）：MYSQL_BIN / MYSQL_PASSWORD / MYSQL_HOST / DB_NAME（默认本机 lumina_dev、root）
set -euo pipefail

MYSQL_BIN=${MYSQL_BIN:-"/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe"}
MYSQL_PASSWORD=${MYSQL_PASSWORD:-123456}
MYSQL_HOST=${MYSQL_HOST:-127.0.0.1}
DB_NAME=${DB_NAME:-lumina_dev}

# 不参与回基线的表：工作流引擎与迁移工具自己的表
EXCLUDED="t.table_name NOT LIKE 'act\\_%' AND t.table_name NOT LIKE 'flw\\_%' AND t.table_name NOT LIKE 'flyway\\_%'"

# 一条 SQL 一次调用；错误信息原样进输出（不吞），只滤掉 mysql 客户端的密码提示行
sql() { "$MYSQL_BIN" -uroot -p"$MYSQL_PASSWORD" -h"$MYSQL_HOST" "$DB_NAME" --default-character-set=utf8mb4 -N -B -e "$1" 2>&1 | grep -v "Using a password" || true; }

# 业务表清单：表名 <TAB> 主键列（来自 information_schema）
table_list() {
  sql "SELECT t.table_name, k.column_name FROM information_schema.tables t
       JOIN information_schema.key_column_usage k ON k.table_schema = t.table_schema AND k.table_name = t.table_name AND k.constraint_name = 'PRIMARY'
       WHERE t.table_schema = '$DB_NAME' AND t.table_type = 'BASE TABLE' AND $EXCLUDED ORDER BY t.table_name;"
}

cmd=${1:-}
file=${2:-}
case "$cmd" in
  snapshot)
    [ -n "$file" ] || { echo "用法: db-baseline.sh snapshot <基线文件>" >&2; exit 2; }
    : > "$file.tmp"
    while IFS=$'\t' read -r table pk; do
      [ -z "$table" ] && continue
      printf '%s\t%s\t%s\n' "$table" "$pk" "$(sql "SELECT COALESCE(MAX(\`$pk\`), 0), COUNT(*) FROM \`$table\`;")" >> "$file.tmp"
    done < <(table_list | tr -d '\r')
    sort -o "$file.tmp" "$file.tmp" && mv "$file.tmp" "$file"
    echo "已记录 $(wc -l < "$file" | tr -d ' ') 张表 → $file"
    ;;
  plan|restore)
    [ -n "$file" ] || { echo "用法: db-baseline.sh $cmd <基线文件>$([ "$cmd" = restore ] && echo ' --yes')" >&2; exit 2; }
    [ -f "$file" ] || { echo "基线文件不存在: $file" >&2; exit 2; }
    if [ "$cmd" = "restore" ] && [ "${3:-}" != "--yes" ]; then
      echo "restore 会删数据：先跑 plan 看清楚，再带 --yes 执行" >&2
      exit 2
    fi
    # 现在的主键列，用来核对基线文件（表结构变了就对不上，宁可停）
    declare -A PK_NOW=()
    while IFS=$'\t' read -r table pk; do [ -n "$table" ] && PK_NOW[$table]=$pk; done < <(table_list | tr -d '\r')
    problems=0
    while IFS=$'\t' read -r table pk maxid count; do
      [ -z "$table" ] && continue
      if [ -z "${PK_NOW[$table]:-}" ]; then echo "跳过 $table：库里已经没有这张表（或没有主键）"; continue; fi
      if [ "${PK_NOW[$table]}" != "$pk" ]; then
        echo "停：$table 的主键列现在是 ${PK_NOW[$table]}，基线记的是 $pk —— 表结构变了，手工处理"; problems=$((problems + 1)); continue
      fi
      read -r now_max now_count < <(sql "SELECT COALESCE(MAX(\`$pk\`), 0), COUNT(*) FROM \`$table\`;")
      [ "$now_max" = "$maxid" ] && [ "$now_count" = "$count" ] && continue
      if ! [[ "$maxid" =~ ^[0-9]+$ && "$now_max" =~ ^[0-9]+$ ]]; then
        echo "需要手工处理：$table 主键不是数字（基线最大值 '$maxid'，现在 '$now_max'；行数 $count → $now_count）"; problems=$((problems + 1)); continue
      fi
      extra=$(sql "SELECT COUNT(*) FROM \`$table\` WHERE \`$pk\` > $maxid;")
      echo "$table: 行数 $count → $now_count，最大 $pk $maxid → $now_max；主键 > $maxid 的行有 $extra 条"
      if [ "$cmd" = "restore" ]; then
        [ "$extra" = "0" ] && { echo "  没有可删的行但数字对不上（有行被改 / 被删）——不处理，手工检查"; problems=$((problems + 1)); continue; }
        echo "  DELETE FROM \`$table\` WHERE \`$pk\` > $maxid  -- 删除 $extra 行"
        out=$(sql "DELETE FROM \`$table\` WHERE \`$pk\` > $maxid;")
        [ -z "$out" ] || echo "  $out"
        read -r after_max after_count < <(sql "SELECT COALESCE(MAX(\`$pk\`), 0), COUNT(*) FROM \`$table\`;")
        if [ "$after_max" = "$maxid" ] && [ "$after_count" = "$count" ]; then
          echo "  已回到基线"
        else
          echo "  删后仍不一致（行数 $after_count / 最大 $after_max）——手工检查"; problems=$((problems + 1))
        fi
      fi
    done < <(tr -d '\r' < "$file")
    if [ "$problems" -gt 0 ]; then echo "有 $problems 处需要手工处理"; exit 1; fi
    [ "$cmd" = "plan" ] && echo "以上是 plan（未做任何修改）"
    ;;
  *)
    sed -n '2,17p' "$0" | sed 's/^# \{0,1\}//' >&2
    exit 2
    ;;
esac
