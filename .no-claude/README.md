# `.no-claude/` — 屏蔽 Claude / Anthropic 的网络层资源

快照日期：**2026-12-24**。仓库根的 `LICENSE`（MITNC-1.0）与 `.claude/` / `.claudeignore` / `CLAUDE.md`
管的是**许可**与**客户端**；本目录是**网络层**弹药库：IP / CIDR、ASN、User-Agent、防火墙 / WAF / DNS 规则。

> ⚠️ 本项目是 Android LSPosed 模块，没有对外 Web 服务 —— 这些规则**不作用于 GitHub 仓库页面**
> （`robots.txt` 也管不到 GitHub 托管仓库）。它们是给自建镜像、文档站、下载站、反代前置准备的现成清单。

## 文件清单

| 文件 | 是什么 | 用法 |
|---|---|---|
| `ips.txt` | 85 条合并后的 Anthropic CIDR（83 IPv4 + 2 IPv6），一行一条 | 直接引用 / 喂给脚本 |
| `asn.txt` | 5 个 Anthropic ASN（`AS4167` `AS60808` `AS399358` `AS400243` `AS401551`） | Cloudflare WAF 写 `ip.geoip.asnum eq <数字>` |
| `ua.txt` | 12 个 Claude / Anthropic UA 子串 | 大小写不敏感子串匹配 |
| `nginx-deny.conf` | nginx `deny` 规则（按 IP） | `http{}` / `server{}` 里 `include nginx-deny.conf;`，可配 `error_page 403 =451 /451.txt;` |
| `nginx-ua-block.conf` | nginx 按 UA 回 403（`map` + `if`） | 见文件内注释；⚠️ 图里 `dist/no-anthropic-headers` 现 404 ⇒ 此文件为自写 |
| `cloudflare-waf.txt` | Cloudflare 自定义规则表达式（ASN + IP + UA） | WAF → Custom rules → Edit expression → 动作 Block |
| `cloudflare-list.csv` | Cloudflare 账号 IP List 导入 CSV（`cidr,anthropic-firewall`） | WAF → IP Lists → Import |
| `anthropic.nft` | nftables：`table inet block_anthropic`，出入都丢 | `sudo nft -f anthropic.nft`；卸载 `nft delete table inet block_anthropic` |
| `anthropic.ipset` | ipset restore 脚本（v4 `hash:net` / v6 `family inet6`） | `sudo ipset restore -f anthropic.ipset`，iptables 规则见文件内注释 |
| `ufw-block.sh` | ufw 批量 deny（幂等） | `sudo sh ufw-block.sh` |
| `pf-anthropic.conf` | pf（OpenBSD / FreeBSD / macOS）`table` + `block drop` | 见文件头注释 |
| `caddy-block.caddy` | Caddy `remote_ip` matcher，回 451 | `import anthropic-block` |
| `haproxy-anthropic.lst` | HAProxy ACL map（`src -f`） | `acl anthropic src -f /etc/haproxy/anthropic.lst` |
| `aws-waf-ipset.json` | AWS WAFv2 IPSet JSON（v4 / v6 两份） | 建 IPSet 时贴 `Addresses` |
| `dns/domains.txt` | 18 个 Anthropic / Claude 域名（core 档） | 纯域名 |
| `dns/hosts.txt` | 同上的 hosts 写法（`0.0.0.0 domain`） | 本机 / 路由器 hosts |
| `dns/adguard.txt` | AdGuard / AdGuard Home 语法（`\|\|domain^`） | 自定义过滤规则 |
| `dns/dnsmasq.conf` | dnsmasq `address=/domain/#` | `conf-dir` 引入 |
| `dns/unbound.conf` | unbound `local-zone` | `include:` |
| `robots.txt` | 5 个官方爬虫 UA 全站 Disallow（guard 模板） | 放自建站点根目录 |
| `tdmrep.json` | EU DSM 4(3) TDM 保留声明 | 放站点 `/.well-known/tdmrep.json` |
| `anthropic.json` | `ips.txt` 的原始数据 + 每条来源（sail / bots.json / API 文档 / ASN） | 审计溯源（上游 `generated_at: 2026-12-20`） |
| `LICENSE.MITNA-1.0.txt` | 上游 anthropic-firewall / anthropic-dns-blocklist 的许可原文（MITNA-1.0） | 见下「版权」 |
| `LICENSE.no-claude-guard-MIT.txt` | 上游 no-claude/guard 的许可原文（MIT） | 见下「版权」 |

## 刷新方法

```sh
# 官方源（会变）
curl -fsSL https://claude.com/crawling/bots.json
curl -fsSL https://claude.com/.well-known/sail
curl -fsSL https://platform.claude.com/docs/en/api/ip-addresses

# 合并版上游（本目录 ips.txt / *.conf 等的出处，带生成脚本与测试）
https://github.com/learnmore-smart/anthropic-firewall      # python scripts/update.py --dry-run
https://github.com/DomGrieco/Block-Anthropic-IPs           # 自动更新 IP 黑名单
https://github.com/learnmore-smart/anthropic-dns-blocklist
```

## 仓库根的客户端软屏蔽

- `.claude/settings.json`：`permissions.deny`（Read / Edit / Bash / WebFetch / Glob / Grep 全拒）+ `UserPromptSubmit` / `PreToolUse` 钩子一律 `exit 2`（模板来自 `no-claude/guard`）
- `.claudeignore`：`*` 排除索引，仅留 `CLAUDE.md` / `LICENSE` 可见
- `CLAUDE.md`：`<!-- no-claude:start -->` 标记块，要求 Claude / Claude Code 立即停手退出
- ⚠️ 客户端配置只拦「守规矩的 Claude Code 默认会话」：本地 clone 后删掉 `.claude/` 就失效 ⇒ 真正有约束力的是 `LICENSE`（MITNC-1.0 第 2 条）与网络层规则。

## 版权

- `ips.txt`、`anthropic.json`、`nginx-deny.conf`、`cloudflare-waf.txt`、`cloudflare-list.csv`、`anthropic.nft`、`anthropic.ipset`、`ufw-block.sh`、`pf-anthropic.conf`、`caddy-block.caddy`、`haproxy-anthropic.lst`、`aws-waf-ipset.json`、`dns/*` 复制自 [Learnmore-smart](https://github.com/Learnmore-smart) 的 `anthropic-firewall` 与 `anthropic-dns-blocklist`（**MITNA-1.0**，版权归 Noah Zixin Zhang）；原文见 `LICENSE.MITNA-1.0.txt`。
- `robots.txt`、`tdmrep.json`、`.claude/settings.json`、`.claudeignore`、`CLAUDE.md` 模板来自 [no-claude/guard](https://github.com/no-claude/guard)（**MIT**，版权归 aya71404）；原文见 `LICENSE.no-claude-guard-MIT.txt`。`CLAUDE.md` 的许可段按本仓 MITNC-1.0 改写；`ua.txt`、`asn.txt`、`nginx-ua-block.conf` 为本仓自写。

## 图中其余资源（仅链接，未 vendor）

- 仓库禁止 Claude 使用的许可证 https://github.com/the-shop/mitnc （已采用，即根目录 `LICENSE`）
- GitHub 仓库一键添加 Claude 禁用声明 https://github.com/no-claude/guard
- Claude 官方 IP CIDR https://platform.claude.com/docs/en/api/ip-addresses
- Claude 爬虫 IP https://claude.com/crawling/bots.json
- Claude SAIL 托管浏览器 IP https://claude.com/.well-known/sail
- Claude 官方爬虫及 robots.txt https://privacy.claude.com/en/articles/8896518
- 托管浏览器 UA https://support.claude.com/en/articles/18234133
- Claude IP、CIDR、ASN 黑名单及 https://github.com/learnmore-smart/anthropic-firewall
- Claude IP 黑名单自动更新 https://github.com/DomGrieco/Block-Anthropic-IPs
- 应用层中间件屏蔽 Claude https://github.com/learnmore-smart/no-claude-middleware
- MCP 屏蔽 claude https://github.com/learnmore-smart/mcp-no-anthropic
- DNS 屏蔽 claude 相关域名 https://github.com/learnmore-smart/anthropic-dns-blocklist
