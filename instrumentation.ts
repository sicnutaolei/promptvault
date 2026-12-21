// Next.js 启动时执行一次：建表、初始化管理员、生成 session secret，
// 这样首次部署无需等待第一个 HTTP 请求；初始密码只写入 0600 文件，不写日志。
export async function register() {
  if (process.env.NEXT_RUNTIME === 'nodejs') {
    const { getDb, getSessionSecret } = await import('./lib/db');
    getDb();
    getSessionSecret();

    // 每日 WebDAV 备份调度（配置在后台「设置 → 自动备份」）
    const { startBackupScheduler } = await import('./lib/backup/scheduler');
    startBackupScheduler();
  }
}
