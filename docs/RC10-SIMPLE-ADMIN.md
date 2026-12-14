# RC10 — Simple Admin
Use /cve (or /cve admin) in game with existing full admin permission.
Main menu: Kelola Toko, Harga & Stok, Pasar, Staff, Pengaturan Toko, Sistem.
Advanced operations remain accessible in submenus and existing commands remain compatible.
The panel uses existing permission, governance, audit and mutation handlers; no data schema or default pricing changes.
Outputs remain in chat; after synchronous operations the panel returns unless another inventory is open.
Console essentials: /cve status, /cve doctor, /cve reload. Recovery commands remain available for authorized operators.
Runtime checks before production: open/return navigation, create shop, bind NPC, add product, price/stock, canceled inputs, unauthorized clicks, audit and safety stop. Build alone is not runtime approval.
