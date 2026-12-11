# Menyambung VisHub ke plugin (3 edit di smali/o6/a.smali + 1 kelas baru)

## 0. Taruh kelas VisHub
Hasil build (artifact `vishub`): `classes.dex`, dan (kalau langkah opsional berhasil) folder `smali/`.
Kalau cuma ada `classes.dex`, buka di Apktool M dan decompile jadi smali.
Salin hasilnya ke `SystemUIPlugin_src/smali/com/noots/vis/` (VisHub.smali + VisHub$1.smali, VisHub$2.smali, ...).

## 1. Konstruktor o6/a (daftarkan view)
Cari baris pertama setelah `.locals 5` di `.method public constructor <init>(Landroid/content/Context;Landroid/util/AttributeSet;)V`:

    invoke-direct {p0, p1, p2, v0}, Landroid/view/View;-><init>(Landroid/content/Context;Landroid/util/AttributeSet;I)V

Tambahkan TEPAT DI BAWAHNYA:

    invoke-static {p0}, Lcom/noots/vis/VisHub;->register(Landroid/view/View;)V

## 2. Method b([B)V (matikan aliran palsu saat Visualizer jalan)
Setelah `.locals 3` pada `.method public final b([B)V`, sisipkan:

    invoke-static {}, Lcom/noots/vis/VisHub;->isActive()Z

    move-result v0

    if-eqz v0, :vis_pass

    return-void

    :vis_pass

(lalu lanjut ke `new-instance v0, Ljava/lang/StringBuilder;` yang asli)

## 3. Method baru x([B)V (jalur data dari VisHub)
Tambahkan di file yang sama, mis. tepat sebelum `.method public final c()V`:

    .method public final x([B)V
        .locals 0

        iput-object p1, p0, Lo6/a;->g:[B

        invoke-virtual {p0}, Landroid/view/View;->postInvalidate()V

        return-void
    .end method

## Tes
    logcat -c; logcat -s VisHub:V
Putar musik, munculkan kartu. Harus muncul "Visualizer jalan, captureSize=1024".
Kalau muncul "Visualizer gagal", kirim stack trace-nya; aliran asli otomatis jalan lagi (tidak crash).

---
# Tahap 2: BarsView menggantikan Lottie voiceprint di kapsul (k6/j)

Urutan:
1. Upload isi zip ke repo (timpa), jalankan workflow `build-vishub`, unduh artifact (classes.dex).
2. Decompile classes.dex (Apktool M, DEX version 039). Hasilnya: VisHub.smali, VisHub$1/$2.smali, BarsView.smali (+ kelas lain jika ada).
3. Timpa/salin semuanya ke SystemUIPlugin_src/smali/com/noots/vis/
4. Dari folder SystemUIPlugin_src jalankan: python3 apply_k6j.py  (harus mencetak "ok")
   Patch o6/a.smali (tahap 1) sudah dipasang sebelumnya; tidak perlu diulang.
5. Build di Apktool M, pasang, restart SystemUI, putar musik.

Cek:  su -c "logcat -d -s VisHub:V AndroidRuntime:E | tail -30"

Catatan:
- Hanya kapsul (k6/j). Kartu besar belum disentuh.
- BarsView dipakai hanya jika teks objek data Lottie mengandung "voiceprint" (asumsi: l6/w mencetak value=...voiceprintDark.json seperti di log ULELite).
  Jika gelombang tetap Lottie biasa setelah dipasang, asumsi itu salah.
