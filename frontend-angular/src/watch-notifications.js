self.addEventListener('install', event => event.waitUntil(self.skipWaiting()));
self.addEventListener('activate', event => event.waitUntil(self.clients.claim()));
self.addEventListener('push', event => {
  let alert;
  try {
    alert = event.data?.json();
  } catch {
    return;
  }
  if (typeof alert?.title !== 'string' || typeof alert.body !== 'string'
      || typeof alert.tag !== 'string' || !alert.tag.startsWith('quantpilot:')) return;
  event.waitUntil(self.registration.showNotification(alert.title, {
    body: alert.body,
    tag: alert.tag
  }));
});
self.addEventListener('notificationclick', event => {
  event.notification.close();
  event.waitUntil((async () => {
    const page = '/live-monitor';
    const windows = await self.clients.matchAll({ type: 'window', includeUncontrolled: true });
    const existing = windows[0];
    if (existing) {
      const tab = await existing.navigate(page);
      if (tab) await tab.focus();
    } else {
      await self.clients.openWindow(page);
    }
  })());
});
