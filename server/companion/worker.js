self.addEventListener("push", event => {
  event.waitUntil(self.registration.showNotification("DigiEye",{body:"A shared conversation is ready to review.",icon:"/icon-192.png",tag:"digieye-history"}));
});
self.addEventListener("notificationclick", event => {
  event.notification.close();
  event.waitUntil(clients.matchAll({type:"window",includeUncontrolled:true}).then(windows => {
    const app = windows.find(w => new URL(w.url).origin === self.location.origin);
    return app ? app.focus() : clients.openWindow("/");
  }));
});
