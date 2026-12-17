# A&M OS

Le système de Maël et Abel. Web app installable (PWA).

## Publier une mise à jour
1. Change la version dans `index.html` (`VERSION`), `sw.js` (`VERSION`) et `version.json`.
2. Ajoute les nouveautés dans `notes` de `version.json`.
3. Push : Vercel redéploie, et les appareils voient « Mise à jour disponible » dans Réglages.
