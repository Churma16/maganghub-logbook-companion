# PRD: Timeline Totol Eksekusi Scheduler

**Tanggal:** 16 Desember 2026  
**Status:** Draft, belum diimplementasi  
**Komponen terdampak:**  
- `background/AttendanceCheckWorker.kt` (titik pencatatan jalur skip)  
- `data/repository/AttendanceRepositoryImpl.kt` (titik pencatatan absensi, pending mentor, sesi)  
- `data/model/SchedulerRunEvent.kt` (baru)  
- `data/storage/SchedulerRunStore.kt` (baru)  
- `util/SchedulerRunRecorder.kt` (baru)  
- `ui/components/SchedulerTimeline*.kt` (baru)  
- `ui/screens/ActivityLogScreen.kt` (titik pemasangan kartu)  
- `ui/viewmodel/AttendanceViewModel.kt` (sumber data untuk UI)

---

## 1. Latar Belakang

Aplikasi ini menjalankan beberapa pengecekan terjadwal di latar belakang: cek status absensi, cek logbook yang menunggu approval mentor, dan pemakaian sesi login. Ketika salah satu pengecekan tidak berjalan, pengguna tidak punya cara untuk membedakan tiga kemungkinan yang berbeda:

1. pengecekan memang tidak dijadwalkan pada jam itu,
2. pengecekan berjalan tetapi sengaja dilewati (dedup, sudah absen, libur, throttle),
3. pengecekan berjalan lalu gagal.

Saat ini ketiganya berujung pada tampilan yang sama: tidak ada apa-apa.

### Kondisi kode saat ini

**Verified** — tidak ada ledger putaran sama sekali. Sepuluh kode event yang ada seluruhnya mencatat *hasil*, bukan *putaran*: `status.check`, `mentor.check`, `reminder.sent`, `reminder.stopped`, `reminder.snooze`, `sso.refresh`, `sso.session`, `monev.request`, `mentor.request`, `mentor.approved`.

**Verified** — jalur skip hanya menulis ke Logcat, bukan ke penyimpanan: `AttendanceCheckWorker.kt:194` (dedup) dan `:218` (jaringan dilewati karena status sudah settle).

**Verified** — `ActivityLog` tidak bisa dipakai untuk ini: retensinya 7 hari dan maksimum 500 entri (`data/model/ActivityLog.kt:38-39`), dan event di dalamnya tidak membedakan "dilewati dengan benar" dari "tidak jalan".

**Verified** — Android tidak menyimpan riwayat alarm yang sudah menyala. Satu-satunya cara mengetahui alarm masih terjadwal adalah `PendingIntent` dengan `FLAG_NO_CREATE` (`background/AttendanceAlarmScheduler.kt:320-324`). Artinya riwayat hanya bisa dibangun dari pencatatan sendiri saat kode berjalan.

---

## 2. Tujuan

1. Menampilkan, untuk **hari ini saja**, garis waktu 00:00–24:00 berisi totol yang menandai kapan pengecekan benar-benar dijalankan.
2. Memisahkan tiga concern menjadi tiga baris, sehingga terlihat bagian mana yang putus.
3. Menjawab pertanyaan "cron jam ini kena atau tidak" tanpa perlu membuka Logcat atau file log.

## 3. Non-Tujuan

1. Bukan grafik riwayat mingguan atau bulanan. Rentang tampilan adalah hari ini.
2. Bukan pengganti notifikasi. Fitur ini tidak mengirim notifikasi apa pun.
3. Bukan penjadwalan ulang. Membaca data tidak mengubah jadwal alarm.
4. Tidak memperbaiki bug penjadwalan yang sudah ada (lihat bagian 14).

---

## 4. Definisi

| Istilah | Arti |
|---|---|
| **Putaran** | Satu eksekusi `AttendanceCheckWorker.doWork()` |
| **Concern** | Satu jenis pengecekan: `ABSENSI`, `PENDING_MENTOR`, `SESI` |
| **Jendela pengingat** | Rentang `startHour`–`endHour` dari `ReminderSettings`, bawaan 16–24 WIB |
| **Totol** | Penanda satu kejadian pada garis waktu, posisinya proporsional terhadap jam kejadian |
| **Trigger terpasang** | Waktu alarm berikutnya yang benar-benar didaftarkan ke `AlarmManager`, disimpan di `state_next_trigger_millis` |
| **Offset** | Selisih menit dari 00:00 WIB, dipakai menghitung posisi totol |

---

## 5. Keputusan Desain

### D1 — Tiga concern, tiga baris

`ABSENSI`, `PENDING_MENTOR`, dan `SESI` dipisah karena jadwal dan mode kegagalannya berbeda.

**Verified** — absensi berjalan tiap putaran (`AttendanceRepositoryImpl.kt:391`). Pending mentor dithrottle dengan TTL dari `mentorRepeatIntervalMinutes`, minimal 60 menit (`:69-70`), dicek di `:432-439`. Sesi bukan langkah, melainkan pembungkus setiap panggilan API lewat `executeWithValidToken` (`:228-300`).

Konsekuensi yang harus diterima: baris `PENDING_MENTOR` akan dominan `○`. Itu benar, bukan kerusakan, dan label barisnya menampilkan TTL aktif (`Pending (3 j)`) supaya tidak disalahartikan.

### D2 — Hanya hari ini, garis 00:00–24:00

Data yang ditampilkan adalah hari berjalan menurut WIB. Riwayat hari sebelumnya disimpan terbatas untuk keperluan debug, tetapi tidak dirender.

### D3 — Jendela potret 8 jam mengikuti pengingat

Kartu di potret menampilkan `[startHour, endHour]` bila durasinya ≤ 12 jam; bila lebih, dipakai 12 jam terakhir yang berakhir di `endHour`. Bawaan `16–24` menghasilkan 8 jam.

Alasan: pada lebar kartu 328dp, jendela 8 jam memberi jarak 20.5dp antar totol berinterval 30 menit, cukup untuk totol 12dp. Jendela 12 jam menyisakan 1.7dp, dan 24 jam mustahil (6.8dp).

**Verified** — slider jam mulai kerja dibatasi 13–20 (`ui/screens/SettingsScreen.kt:651`) dan `endHour` tidak dapat diubah dari UI, sehingga jendela potret selalu 4–11 jam. Aturan potong 12 jam dipertahankan sebagai pengaman, bukan jalur yang biasa terpakai.

### D4 — Posisi totol mengikuti timestamp, bukan slot jam

Totol diletakkan pada posisi kontinu:

```
x = railWidth * (menitSejak00WIB + detik / 60) / 1440
```

Alasan: jadwal tidak pernah bulat. Alarm memakai jitter acak `Random.nextInt(-3, 4)` (`background/AttendanceAlarmScheduler.kt:231`), interval efektif `rawInterval + jitter` minimal 10 menit (`:264`), dan trigger berikutnya dihitung dari waktu alarm menyala `nowWib.plusMinutes(effectiveInterval)` (`:289`). Deret 16:03, 16:34, 17:05 adalah bentuk normalnya.

Kalau totol ditempel ke slot jam, garis akan selalu tampak meleset dari jadwal.

### D5 — Maksimum satu totol rencana

Hanya trigger berikutnya yang digambar sebagai totol berongga. Nilainya dibaca dari state scheduler (lihat D11), bukan dihitung ulang di UI. Totol rencana lebih dari satu tidak digambar karena interval diundi ulang setiap penjadwalan (`background/AttendanceAlarmScheduler.kt:231` dan `:264`), sehingga prediksi dua langkah ke depan adalah karangan.

### D6 — Expand memaksa rotasi landscape

Tombol expand membuka tampilan sehari penuh 00:00–24:00 dalam orientasi landscape yang dipaksa, karena hanya lebar landscape (~800dp) yang memberi jarak memadai untuk 24 jam (16.7dp per 30 menit).

### D7 — Retensi 3 hari

Kejadian disimpan sampai 3 hari terakhir (batas hari WIB), dipangkas saat tulis dan saat baca.

### D8 — Penyimpanan terpisah dari log aktivitas

Ledger memakai berkas preferensi sendiri, `maganghub_scheduler_runs`, bukan `pref_activity_logs`. Alasannya: retensi berbeda, bentuk data berbeda, dan pembersihan log tidak boleh ikut menghapus ledger. Tombol hapus riwayat di `ActivityLogScreen` membersihkan keduanya.

### D9 — Satu putaran menulis tiga record

Setiap eksekusi worker wajib menulis record untuk ketiga concern, termasuk jalur yang langsung return (dedup, cooldown, gagal). Tanpa aturan ini, satu baris bisa punya record sementara baris lain kosong, dan garis waktu berbohong: baris kosong akan terbaca "tidak jalan" padahal putarannya jalan.

### D10 — Riwayat tidak pernah dihitung ulang

Totol lampau adalah fakta bertimestamp, bukan proyeksi. Mengubah interval tidak boleh menggeser, menghapus, atau menambah kejadian yang sudah tercatat.

Dua alasan:

1. **Verified** — interval efektif berubah setiap putaran karena `rawInterval + Random.nextInt(-3, 4)` (`background/AttendanceAlarmScheduler.kt:231`) dan `nowWib.plusMinutes(effectiveInterval)` (`:289`). Tidak ada satu angka pun yang dapat merekonstruksi jadwal lampau.
2. Garis waktu yang berubah saat pengaturan diubah membuat pengguna kehilangan bukti: kejadian yang tadi terlihat pada 17:05 bisa bergeser hanya karena interval digeser.

Yang boleh berubah saat pengaturan berubah hanyalah bagian yang belum terjadi: totol `◌`, label TTL baris pending, dan batas jendela potret.

### D11 — Totol rencana dibaca dari state scheduler, bukan dihitung ulang

UI tidak boleh memanggil `calculateNextTriggerMillis`. **Verified** — fungsi itu mengundi ulang jitter pada setiap pemanggilan (`background/AttendanceAlarmScheduler.kt:231`) dan ikut memicu `checkAndResetDailyRollover` (`:218`), sehingga hasilnya berbeda dengan alarm yang benar-benar terpasang.

Waktu trigger yang benar-benar dipasang disimpan saat penjadwalan, mengikuti pola helper yang sudah ada di berkas itu (`PREFS_SCHEDULER_STATE` di `background/AttendanceAlarmScheduler.kt:31`, helper getter/setter di `:43-103`):

```kotlin
// ditambahkan di dalam objek AttendanceAlarmScheduler
private const val KEY_NEXT_TRIGGER_MILLIS = "state_next_trigger_millis"

fun setNextTriggerMillis(context: Context, triggerMillis: Long) {
    context.getSharedPreferences(PREFS_SCHEDULER_STATE, Context.MODE_PRIVATE)
        .edit()
        .putLong(KEY_NEXT_TRIGGER_MILLIS, triggerMillis)
        .apply()
}

fun getNextTriggerMillis(context: Context): Long =
    context.getSharedPreferences(PREFS_SCHEDULER_STATE, Context.MODE_PRIVATE)
        .getLong(KEY_NEXT_TRIGGER_MILLIS, 0L)
```

`setNextTriggerMillis` dipanggil satu kali di `scheduleNextAlarm`, setelah `triggerEpochMillis` ditentukan (`:154-158`) dan sebelum alarm didaftarkan. Nilai `0L` dari `getNextTriggerMillis` diperlakukan sebagai "belum ada", sehingga `◌` tidak digambar.

### D12 — Totol rencana baris pending mengikuti TTL

Baris pending tidak mengikuti jam alarm, melainkan TTL `mentorRepeatIntervalMinutes` (`data/repository/AttendanceRepositoryImpl.kt:69-70`, dicek di `:432-439`). Aturan gambar:

```
pendingBerikutnya = lastMentorCheck + TTL
◌ baris pending digambar hanya jika pendingBerikutnya <= nextTriggerMillis
```

Kalau TTL belum lewat saat alarm berbunyi, putaran itu tidak mengambil data pending, sehingga tidak boleh ada totol rencana di barisnya. Keterangan "paling cepat 19:36" hanya muncul di lembar detail, bukan di garis.

Baris `ABSENSI` dan `SESI` selalu memakai `nextTriggerMillis`, karena keduanya ikut setiap putaran.

---

## 6. Model Data

```kotlin
enum class SchedulerConcern {
    ABSENSI,
    PENDING_MENTOR,
    SESI
}

enum class SchedulerRunOutcome {
    RAN,                // berjalan dan berhasil
    REFRESHED,          // sesi: token kosong lalu login, atau 401 lalu refresh SSO
    SKIPPED_DUPLICATE,  // dedup 2 menit
    SKIPPED_SETTLED,    // status sudah settle, jaringan dilewati
    SKIPPED_HOLIDAY,    // libur atau hari libur terjadwal
    SKIPPED_INACTIVE,   // magang tidak aktif
    SKIPPED_NOT_DUE,    // pending mentor belum jatuh tempo
    FAILED_COOLDOWN,    // 429 / 403
    FAILED_NETWORK,     // kegagalan lain
    FAILED_AUTH         // sesi tidak bisa dipulihkan
}

data class SchedulerRunEvent(
    val timestampMillis: Long,
    val concern: SchedulerConcern,
    val outcome: SchedulerRunOutcome,
    val triggerSource: String?
)
```

Tidak ada ringkasan tersimpan. Seluruh agregasi (glyph, penggabungan totol, jendela) dihitung saat render oleh fungsi murni di `SchedulerRunTimeline`.

Volume: sekitar 40 putaran per hari × 3 concern = ~120 kejadian, tiga hari ~360 kejadian, sekitar 25 KB JSON.

Sifat data: **append-only**. Tidak ada operasi ubah atau hapus per kejadian. Satu-satunya penghapusan adalah pemangkasan retensi dan pembersihan manual dari dialog hapus riwayat.

---

## 7. Peta Instrumentasi

### 7.1 `ABSENSI`

| Lokasi | Kondisi | Outcome |
|---|---|---|
| `AttendanceCheckWorker.kt:196` | dedup otomatis | `SKIPPED_DUPLICATE` |
| `:218` | status settle, jaringan dilewati | `SKIPPED_SETTLED` |
| `:225` | repository tidak tersedia | `FAILED_NETWORK` |
| `:266` | 429 / 403 | `FAILED_COOLDOWN` |
| `:277` | gagal setelah retry | `FAILED_AUTH` bila `UnauthorizedSessionException`, selain itu `FAILED_NETWORK` |
| `:340` | `homeData == null` | `RAN` |
| `:354` | presensi sudah lengkap | `RAN` |
| `:362` | libur | `SKIPPED_HOLIDAY` |
| `:369` | magang tidak aktif | `SKIPPED_INACTIVE` |
| `:378` | di luar jendela pengingat | `RAN` |
| `:393` | pengingat terkirim | `RAN` |

### 7.2 `PENDING_MENTOR`

| Lokasi | Kondisi | Outcome |
|---|---|---|
| `AttendanceCheckWorker.kt:207-219` | status settle dan belum jatuh tempo | `SKIPPED_NOT_DUE` |
| `AttendanceRepositoryImpl.kt:457-459` | throttle TTL di dalam `checkAttendance` | `SKIPPED_NOT_DUE` |
| `AttendanceRepositoryImpl.kt:526` | `syncPendingMentorReviews` selesai | `RAN` / `FAILED_*` |
| `AttendanceRepositoryImpl.kt:452-456` | fetch pendukung gagal (best effort) | `FAILED_NETWORK` |

Pencatatan keputusan throttle hanya dilakukan di repository, karena worker dan repository sama-sama memanggil `isMentorCheckDue` dengan parameter identik; mencatat di dua tempat akan menghasilkan record ganda untuk satu keputusan.

### 7.3 `SESI`

| Lokasi | Kondisi | Outcome |
|---|---|---|
| `AttendanceRepositoryImpl.kt:290` | 401 lalu refresh berhasil | `REFRESHED` |
| `AttendanceRepositoryImpl.kt:252` | tidak ada token, auto-login berhasil | `REFRESHED` |
| `AttendanceRepositoryImpl.kt:244` | tidak ada token dan tidak bisa login | `FAILED_AUTH` |
| `AttendanceRepositoryImpl.kt:216` | auto-login ditangguhkan | `FAILED_AUTH` |
| `executeWithValidToken` selesai tanpa refresh | token dipakai apa adanya | `RAN` |

Baris `SESI` dihitung dari kejadian per panggilan, lalu digabung saat render. Prioritas tampilan bila satu hari punya beberapa outcome: `FAILED_AUTH` > `REFRESHED` > `RAN` > `SKIPPED_*`.

---

## 8. Aturan Tampilan

### 8.1 Glyph

| Glyph | Arti | Outcome |
|---|---|---|
| `●` | jalan | `RAN` |
| `◑` | sesi diperbarui | `REFRESHED` |
| `○` | dilewati | `SKIPPED_*` |
| `✕` | gagal | `FAILED_*` |
| `◌` | belum terjadi | trigger berikutnya |

### 8.2 Penggabungan totol

Tap target 32dp, sedangkan dua kejadian bisa berjarak 10 menit (interval minimum). Bila dua kejadian atau lebih berada dalam satu baris pada jarak kurang dari 32dp, digambar sebagai satu totol dengan warna outcome terburuk dan jumlah kejadian ditampilkan di lembar detail.

Prioritas terburuk: `FAILED_*` > `REFRESHED` > `RAN` > `SKIPPED_*`.

### 8.3 Mockup potret (jendela 16:00–24:00)

```
         16      18      20      22    24
Absensi  ●·●·●·●·●·●·····················
Pending  ●·●·●·●·○·●·····················
Sesi     ●·●·●·◑·●·●·····················
                   |                       sekarang 18:40
```

Area setelah penanda "sekarang" diredupkan dan hanya memuat satu totol `◌` pada trigger berikutnya.

### 8.4 Mockup lanskap (00:00–24:00)

```
         00                      06                      12                      18                    24
Absensi  ················································●···············●·●·●·●·●·●·····················
Pending  ················································●···············●·●·●·●·○·●·····················
Sesi     ················································●···············●·●·●·◑·●·●·····················
                                                                                   |                       sekarang
```

### 8.5 Aktivitas di luar jendela potret

Kejadian sebelum `startHour` (misal cek manual 09:02) tidak muat di jendela 8 jam. Ditampilkan penanda di tepi kiri: `‹ 2 aktivitas lebih awal`, yang bila ditekan membuka tampilan sehari penuh.

### 8.6 Legenda dan aksesibilitas

Legenda memakai glyph yang sama dengan garis. Setiap totol punya `contentDescription` berisi jam, concern, dan outcome dalam bahasa Indonesia, misalnya "Sesi login, 17:36, token diperbarui".

### 8.7 Perubahan pengaturan saat aplikasi terbuka

| Pengaturan | Batas | Riwayat | Yang berubah langsung |
|---|---|---|---|
| Interval absensi | 15–120 menit (`SettingsScreen.kt:679-680`) | diam | posisi `◌` mengikuti alarm yang dipasang ulang |
| Interval cek pending | 1–24 jam (`SettingsScreen.kt:851-852`) | diam | label `Pending (x j)` dan `◌` baris pending |
| Jam mulai kerja | 13–20 (`SettingsScreen.kt:651`) | diam | seluruh totol digambar ulang terhadap jendela baru |
| Pengingat mentor aktif/nonaktif | `SettingsScreen.kt:813-816` | diam | baris pending meredup, `◌` baris pending hilang |

**Verified** — perubahan setting sudah memicu pemasangan ulang alarm (`ui/viewmodel/AttendanceViewModel.kt:283`), sehingga `◌` boleh langsung bergeser tanpa menunggu siklus berikutnya.

Efek visual yang disengaja: bila interval diubah pada tengah hari, garis akan memperlihatkan jarak antar totol yang berbeda antara bagian lampau dan bagian sesudahnya. Itu bentuk yang benar, bukan cacat render.

---

## 9. Perilaku Rotasi

**Verified** — `MainActivity` tidak dikunci orientasi (`app/src/main/AndroidManifest.xml:39-45`, tidak ada `android:screenOrientation`) dan tidak mendeklarasikan `android:configChanges`. Setiap rotasi membuat ulang Activity.

Karena itu, memaksa landscape punya jebakan: activity baru lahir dengan orientasi manifest, sementara perangkat masih fisik potret, sehingga activity bisa berbalik ke potret dan memicu pembuatan ulang berulang.

Mitigasi yang dipakai:

1. Flag `isExpanded` disimpan di `AttendanceViewModel`, bukan di state Composable, supaya bertahan melewati pembuatan ulang.
2. Orientasi diterapkan di `MainActivity.onCreate` sebelum `setContent`, dibaca dari ViewModel. Penerapan setelah layout selesai memicu kedipan tambahan.
3. Saat ditutup, orientasi dikembalikan ke `SCREEN_ORIENTATION_UNSPECIFIED` lalu flag dimatikan.
4. Back press saat mode landscape diperlakukan sebagai tutup, bukan keluar aplikasi.
5. Diuji pada Android 12+ dengan kunci rotasi sistem aktif.

Bila di perangkat tertentu rotasi paksa tetap berputar balik, fallback yang sudah disiapkan: tampilan penuh potret dengan garis 24 jam yang dapat digeser horizontal, tanpa memaksa orientasi.

---

## 10. Penyimpanan dan Retensi

| Aspek | Ketentuan |
|---|---|
| Berkas | `maganghub_scheduler_runs` (preferensi biasa, bukan terenkripsi) |
| Kunci | `runs` berisi array JSON |
| Format | `[{"timestampMillis":1734000000000,"concern":"ABSENSI","outcome":"RAN","triggerSource":"alarm"}]` |
| Retensi | 3 hari WIB terakhir |
| Batas keras | 2000 kejadian, dibuang dari yang tertua |
| Pemangkasan | saat tulis dan saat baca |
| Pembersihan | tombol hapus riwayat di `ActivityLogScreen` menghapus log aktivitas dan ledger sekaligus |
| Trigger berikutnya | kunci `state_next_trigger_millis` di berkas `maganghub_scheduler_state` yang sudah dipakai scheduler |

Isi ledger tidak memuat data pribadi, hanya waktu, jenis pengecekan, dan hasil.

Kunci trigger sengaja tidak disimpan di berkas ledger: sumber kebenarannya adalah penjadwalan, bukan pencatatan. Berkas `maganghub_scheduler_state` sudah menjadi tempat state penjadwalan (`background/AttendanceAlarmScheduler.kt:31-37`), jadi kunci baru mengikuti pola yang sama.

---

## 11. Komponen dan Signature

```kotlin
// util/SchedulerRunRecorder.kt
object SchedulerRunRecorder {
    fun isSchedulerTrigger(triggerSource: String?): Boolean
    fun record(
        concern: SchedulerConcern,
        outcome: SchedulerRunOutcome,
        triggerSource: String? = null,
        timestampMillis: Long = System.currentTimeMillis()
    )
    fun recordFailure(concern: SchedulerConcern, error: Throwable, triggerSource: String? = null)
    fun outcomeForFailure(error: Throwable): SchedulerRunOutcome
}

// data/storage/SchedulerRunStore.kt
class SchedulerRunStore private constructor(context: Context) {
    fun getEvents(nowMillis: Long = System.currentTimeMillis()): List<SchedulerRunEvent>
    fun append(event: SchedulerRunEvent, nowMillis: Long = System.currentTimeMillis())
    fun clear()

    companion object {
        fun get(context: Context): SchedulerRunStore
    }
}

// data/model/SchedulerRunEvent.kt, fungsi murni
object SchedulerRunTimeline {
    fun windowBoundsMinutes(startHour: Int, endHour: Int): IntRange
    fun fractionWithinWindow(timestampMillis: Long, windowStartMinute: Int, windowEndMinute: Int): Float?
    fun clusterEvents(events: List<SchedulerRunEvent>, maxGapMillis: Long = 10 * 60_000L): List<SchedulerRunCluster>
    fun absensiOutcomeFor(isAttendanceAlreadyConfirmed: Boolean, networkSkipped: Boolean): SchedulerRunOutcome
    fun glyphFor(outcome: SchedulerRunOutcome): String
    fun nextTriggerFor(
        concern: SchedulerConcern,
        armedTriggerMillis: Long,
        lastMentorCheckMillis: Long,
        mentorTtlMillis: Long
    ): Long?
}

// ui/components/SchedulerTimeline.kt
@Composable
fun SchedulerTimelineCard(
    events: List<SchedulerRunEvent>,
    nextTriggerMillis: Long,
    lastMentorCheckMillis: Long,
    mentorTtlMillis: Long,
    mentorReminderEnabled: Boolean,
    startHour: Int,
    endHour: Int,
    onExpand: () -> Unit
)

@Composable
fun SchedulerTimelineFullScreen(
    events: List<SchedulerRunEvent>,
    nextTriggerMillis: Long,
    lastMentorCheckMillis: Long,
    mentorTtlMillis: Long,
    mentorReminderEnabled: Boolean,
    onDismiss: () -> Unit
)
```

`SchedulerRunRecorder.record` tidak boleh melempar exception. Pola yang diikuti sama dengan `ActivityLogRecorder.record` (`util/ActivityLogRecorder.kt`), termasuk `catch (_: Throwable)` dan pengambilan storage secara lazy.

Parameter `nextTriggerMillis` pada kedua komponen UI berasal dari `state_next_trigger_millis` (D11), bukan dari pemanggilan `calculateNextTriggerMillis` di UI.

---

## 12. Kasus Tepi

| Kasus | Perilaku |
|---|---|
| Belum ada kejadian hari ini | Garis kosong dengan keterangan "Belum ada putaran hari ini" |
| Hari libur | Baris absensi `○`, pending tetap `●` bila jatuh tempo |
| Lintas tengah malam | Kejadian 00:05 masuk hari baru; `dayIso` selalu dihitung ulang dari WIB |
| Zona waktu perangkat bukan WIB | Seluruh konversi memakai `ZoneId.of("Asia/Jakarta")`, tidak memakai zona perangkat |
| Jam perangkat dimundurkan | Kejadian bertimestamp masa depan dipotong ke batas kanan garis, tidak digambar di luar kanvas |
| Sesi kedaluwarsa | Baris `SESI` `✕`, baris absensi `✕` pada jam yang sama, kecuali sudah pulih |
| 429 / 403 | Ketiga baris `✕` pada jam itu, alarm dijadwalkan ulang sesuai cooldown |
| Interval diubah pengguna | Hanya memengaruhi kejadian berikutnya; kejadian lama tidak dihitung ulang |
| Jendela pengingat > 12 jam | Kartu potret memakai 12 jam terakhir yang berakhir di `endHour` |
| Interval diubah pada tengah hari | Totol lampau tetap di posisinya, totol sesudahnya mengikuti interval baru |
| Kunci `state_next_trigger_millis` belum ada | `◌` tidak digambar, garis tetap menampilkan riwayat |
| Pengingat dinonaktifkan | `◌` hilang dan tidak ada putaran baru, riwayat tetap terlihat |
| TTL pending lebih lama daripada sisa hari | Tidak ada `◌` di baris pending sampai TTL lewat |

---

## 13. Rencana Pengujian

Unit test, tanpa dependensi Android. Status: [x] dikerjakan, [ ] ditunda.

1. [x] `glyphFor` memetakan setiap outcome ke glyph yang benar.
2. [x] `windowBoundsMinutes` menghasilkan 16–24 untuk bawaan, 12–24 saat jendela lebih dari 12 jam, dan tidak pernah melewati 0–24.
3. [x] `clusterEvents` menggabungkan kejadian berjarak di bawah ambang, memilih outcome terburuk, dan menghitung jumlah anggota.
4. [x] Posisi totol: 20:00 pada jendela 16–24 menghasilkan fraksi 0.5, dan `fractionWithinWindow` mengembalikan `null` di luar jendela.
5. [x] Pemangkasan retensi: hanya 3 hari terakhir yang dipertahankan.
6. [ ] `SchedulerRunRecorder.record` tidak melempar saat storage melempar (butuh store yang bisa di-inject, lihat 18.9).
7. [ ] Jalur dedup worker menulis record untuk ketiga concern (butuh Robolectric, lihat 18.9).
8. [x] `nextTriggerFor` mengembalikan `null` untuk `PENDING_MENTOR` ketika `lastMentorCheck + TTL` jatuh setelah trigger berikutnya.
9. [x] `nextTriggerFor` mengembalikan `armedTriggerMillis` untuk `ABSENSI` dan `SESI` selama trigger tersedia.
10. [ ] Menyimpan `ReminderSettings` baru tidak mengubah daftar kejadian yang sudah tersimpan (lihat 18.9).
11. [ ] `scheduleNextAlarm` menulis `state_next_trigger_millis` (lihat 18.9).
12. [x] `absensiOutcomeFor` mengembalikan `SKIPPED_SETTLED` saat kehadiran sudah lengkap atau jaringan dilewati.
13. [x] `isSchedulerTrigger` menerima sumber scheduler dan menolak sumber aksi pengguna.
14. [x] `outcomeForFailure` memetakan sesi, cooldown, dan jaringan ke outcome berbeda.

Manual test:

1. Hari normal: buka aplikasi sore hari, pastikan totol 16:03-an muncul tidak rata dengan garis jam.
2. Expand: tekan tombol, layar berputar ke landscape, tutup, layar kembali potret tanpa putaran berulang.
3. Rotasi terkunci: ulangi dengan kunci rotasi sistem aktif.
4. Hapus riwayat: ledger dan log aktivitas sama-sama kosong.
5. Ubah interval absensi saat garis sudah terisi: totol lampau tidak bergeser, totol `◌` pindah.
6. Ubah interval pending dari 3 jam ke 1 jam: label baris berubah dan `◌` pending muncul bila TTL sudah lewat.

---

## 14. Di Luar Ruang Lingkup

1. `AttendanceCheckWorker.enqueuePeriodicCheck` hanya dipanggil dari `background/BootReceiver.kt:31`, sehingga pekerjaan periodik tidak pernah dijadwalkan pada perangkat yang tidak pernah reboot. Ini bug tersendiri dan tidak diperbaiki di PR ini.
2. Tiga definisi zona WIB yang terduplikasi (`ZONE_WIB`, `WIB_ZONE`) tidak disatukan di PR ini.
3. Widget tidak menampilkan garis waktu.
4. Tidak ada penjelajahan riwayat hari sebelumnya di UI.
5. Tidak ada ekspor CSV atau JSON.

---

## 15. Estimasi

| Bagian | Perkiraan baris |
|---|---|
| Model, enum, fungsi murni (termasuk `nextTriggerFor`) | 220 |
| Store dan recorder | 90 |
| Persist trigger scheduler | 20 |
| Instrumentasi worker dan repository | 70 |
| Komponen Compose (kartu, garis, layar penuh) | 250 |
| Test | 230 |
| **Total** | **~880** |

---

## 16. Risiko

| Risiko | Dampak | Mitigasi |
|---|---|---|
| Rotasi paksa memicu putaran berulang di sebagian perangkat | Layar berkedip, tidak bisa menutup | Flag di ViewModel, terapkan di `onCreate`, fallback tanpa rotasi |
| Serialisasi JSON pada setiap kejadian | I/O berlebih | Batas 2000 kejadian, `apply()` asinkron |
| Pencatatan menggandakan record | Totol ganda | Satu titik keputusan per concern, diuji dengan unit test |
| Baris pending dominan `○` disalahartikan sebagai rusak | Kebingungan pengguna | Label TTL pada baris dan keterangan di lembar detail |
| `◌` menunjuk waktu yang tidak akan pernah terjadi | Pengguna menunggu alarm yang salah | Baca `state_next_trigger_millis`, buang trigger yang sudah lewat, dan baca ulang tiap kali tampilan penuh ditutup |
| Riwayat ikut berubah saat interval diedit | Bukti hilang, garis tidak bisa dipercaya | Event append-only dan diuji lewat test nomor 10 |

---

## 17. Checklist Implementasi

- [x] `SchedulerConcern`, `SchedulerRunOutcome`, `SchedulerRunEvent`
- [x] `SchedulerRunTimeline` beserta unit test
- [x] `SchedulerRunStore` (unit test store ditunda, lihat catatan 18.5)
- [x] `SchedulerRunRecorder`
- [x] Persist `state_next_trigger_millis` di `scheduleNextAlarm`
- [x] `nextTriggerFor` dengan aturan TTL baris pending
- [x] Instrumentasi jalur absensi di worker
- [x] Instrumentasi pending mentor dan sesi di repository
- [x] Penyaringan sumber: hanya putaran scheduler yang masuk ledger (18.7)
- [x] `◌` pending disembunyikan saat pengingat mentor nonaktif
- [x] Store aman untuk penulis ganda (lock proses dan satu instance, 18.10)
- [x] `SchedulerTimelineCard` dan garis waktu
- [x] `SchedulerTimelineFullScreen` dengan rotasi paksa
- [ ] Penanda aktivitas di luar jendela potret (lihat catatan 18.3)
- [x] Pemasangan kartu di `ActivityLogScreen`
- [x] Penghapusan bersama pada dialog hapus riwayat
- [ ] `contentDescription` setiap totol (lihat catatan 18.2)
- [ ] Unit test jalur pencatatan worker dan repository (lihat catatan 18.9)

---

## 18. Catatan Implementasi

Deviasi yang disengaja dari rancangan di atas, beserta alasannya.

### 18.1 Ambang penggabungan totol memakai 10 menit, bukan 32dp

Rancangan 8.2 memakai jarak 32dp. Dengan jendela potret 8 jam pada lebar rel sekitar 300dp,
32dp setara sekitar 50 menit, sehingga totol interval 30 menit akan selalu menyatu dan garis
kehilangan gunanya. Implementasi memakai jarak waktu tetap 10 menit
(`SchedulerRunTimeline.clusterEvents`), yang hanya menggabungkan kejadian dari putaran yang
sama (misalnya `REFRESHED` lalu `RAN` beberapa milidetik kemudian), bukan putaran berbeda.

### 18.2 Semantik per baris, bukan per totol

Totol digambar di `Canvas`, yang tidak bisa menerima sentuhan per titik tanpa menambah
hit-testing manual. Sebagai gantinya setiap baris concern memasang satu `contentDescription`
berisi daftar totol ("Absensi: 16:03 jalan, 16:33 dilewati, status sudah lengkap"). Lembar
detail saat totol ditekan tidak dibuat pada PR ini.

### 18.3 Kejadian di luar jendela potret tidak ditandai

Rancangan meminta penanda khusus untuk aktivitas di luar rentang jendela. Implementasi
memilih tidak menggambar apa pun di luar jendela dan mengandalkan mode 24 jam untuk melihat
seluruh hari. Alasannya: penanda tambahan di ujung rel akan terlihat seperti totol palsu.

### 18.4 Kepemilikan record per concern (revisi)

Deviasi dari D9. Tidak setiap concern ditulis di setiap tempat:

- `ABSENSI` ditulis setiap putaran worker, termasuk jalur dilewati dan gagal. Bila kehadiran hari itu sudah lengkap, outcome-nya `SKIPPED_SETTLED` walaupun putaran itu tetap menjalankan cek mentor (`SchedulerRunTimeline.absensiOutcomeFor`): tidak ada permintaan absensi yang terjadi, jadi menulis `RAN` akan berbohong. Aturan yang sama berlaku saat putaran gagal: kegagalan cek mentor pada hari yang absensinya sudah lengkap tidak menulis `✕` di baris absensi.
- `PENDING_MENTOR` ditulis oleh worker hanya pada keputusan yang diambil worker sendiri: duplikat, tidak jatuh tempo, repository tidak tersedia, atau gagal sebelum cek mentor dimulai. Kegagalan saat repository gagal disiapkan tetap dicatat worker di baris pending walaupun kehadiran sudah lengkap, karena cek mentor belum sempat berjalan. Begitu cek mentor berjalan, repository yang menulis satu record pending, termasuk saat fetch-nya gagal (`MentorSyncResult.fetchFailed` menjadi `FAILED_NETWORK`). Satu kegagalan tidak boleh menjadi dua totol.
- `SESI` ditulis di repository pada titik pemakaian token: sukses, diperbarui, atau gagal, termasuk kegagalan login otomatis di awal `executeWithValidToken` dan kegagalan pada blok ulang setelah 401. Yang masuk baris ini hanya kegagalan yang menyangkut sesi (`UnauthorizedSessionException`, `KemnakerAuthException`, `RateLimitedException`, `ForbiddenException`); kegagalan jaringan biasa dan bug pemrosesan tidak dicatat, sama seperti percobaan pertama yang juga tidak mencatatnya. Putaran yang melewati jaringan tidak menyentuh sesi, dan menulis `○` di sana akan menyatakan sesuatu yang tidak terjadi.

Bila sesi diperbarui pada putaran yang sama, penggabungan 18.1 membuat satu totol dengan outcome `◑`.

### 18.5 Retensi store diuji lewat fungsi murni

`SchedulerRunTimeline.retainRecent` diuji langsung. `SchedulerRunStore` hanya membungkus `SharedPreferences` dan memanggil fungsi murni itu, sehingga tidak ada unit test Android instrumented tambahan pada PR ini.

### 18.6 Rotasi ditangani di layar, bukan di ViewModel

Flag perlu bertahan melewati pembuatan ulang Activity saat rotasi. `rememberSaveable` di `ActivityLogScreen` sudah memenuhi itu, sehingga tidak perlu state tambahan di ViewModel.

### 18.7 Hanya putaran scheduler yang masuk ledger

Baris ini menjawab pertanyaan "apakah cron-nya jalan", jadi `SchedulerRunRecorder.record` membuang sumber aksi pengguna (`manual`, `app_launch`, `widget`, `login`, dan `notification` dari tombol aksi di notifikasi). Aksi itu tetap tercatat di log aktivitas seperti sebelumnya. Tanpa penyaringan, tombol manual akan mengisi baris `SESI` dan `PENDING_MENTOR` sementara baris `ABSENSI` tetap kosong, dan garis berhenti menjadi bukti jadwal. Alarm tetap masuk karena `AttendanceAlarmReceiver` menandai putarannya dengan sumber `alarm`; `notification` hanya dipakai tombol "Sudah isi" dan "Cek Ulang".

### 18.8 Retensi dipangkas terhadap jam saat dibaca

`SchedulerRunTimeline.retainRecent` memakai `nowMillis` yang diberikan pemanggil, bukan jam yang disimpan saat menulis. Jam perangkat yang melompat ke depan karena itu membuang riwayat lebih awal dan tidak bisa dikembalikan. Alternatifnya adalah memangkas terhadap jam tulis terakhir, tetapi itu menyembunyikan entri yang sudah terlalu tua jika aplikasi lama tidak dibuka. PR ini memilih pemangkasan terhadap jam baca.

### 18.9 Jalur pencatatan worker dan repository belum diuji otomatis

Butir 6, 7, 10, dan 11 pada bagian 13 belum dikerjakan. Jalur-jalur itu berada di `AttendanceCheckWorker` dan `AttendanceRepositoryImpl` yang memerlukan `SharedPreferences`, `WorkManager`, dan klien jaringan, sehingga butuh store dan repository yang bisa di-inject atau uji Robolectric. Yang diuji sekarang adalah keputusan murninya (`absensiOutcomeFor`, `isSchedulerTrigger`, `outcomeForFailure`), bukan pemanggilnya. Konsekuensinya: salah pilih outcome di satu call site masih hanya tertangkap review manual.

### 18.10 Store diserialkan dan dipakai lewat satu instance

`append` adalah baca-ubah-tulis, sedangkan penulisnya ada tiga (worker, service, UI) dan `clear()` bisa berjalan bersamaan. Karena itu semua operasi masuk ke satu lock di companion dan seluruh pemanggil memakai `SchedulerRunStore.get(context)`, bukan membuat instance baru per pemanggilan. Tanpa itu dua penulis yang membaca daftar yang sama akan saling menimpa, dan `clear()` bisa "hidup kembali" karena append yang sudah membaca sebelum penghapusan menulis ulang daftar lama.

