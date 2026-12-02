package sinarmart.model;

import sinarmart.database.Koneksi;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Layanan Server (Simulasi Backend / Sinkronisasi Online Sinar Mart)
 * Menerapkan Idempotency Deduplication menggunakan Unique Key (UUID)
 * untuk mencegah pencatatan transaksi ganda (Menyelesaikan Bukti 1 & 2).
 */
public class LayananServer {
    private static LayananServer instance;

    private boolean online = true;
    private final Set<String> processedKeys = Collections.synchronizedSet(new HashSet<>());
    private final Map<String, Transaksi> serverTransactions = Collections.synchronizedMap(new HashMap<>());

    public static synchronized LayananServer getInstance() {
        if (instance == null) {
            instance = new LayananServer();
        }
        return instance;
    }

    public LayananServer() {
        this.online = true;
    }

    /**
     * Mengirim transaksi ke server.
     * Mengembalikan true jika transaksi baru berhasil dicatat.
     * Mengembalikan false jika transaksi diabaikan karena duplikat (Idempotent).
     * Melempar Exception jika server sedang offline.
     */
    public synchronized boolean kirimTransaksi(Transaksi t) {
        if (!online) {
            throw new IllegalStateException("Koneksi jaringan terputus (Layanan Server Offline)!");
        }

        if (t == null) {
            throw new IllegalArgumentException("Payload transaksi tidak boleh kosong!");
        }

        // PENGECEKAN IDEMPOTENSI (MENCEGAH TRANSAKSI GANDA BUKTI 1 & 2)
        if (processedKeys.contains(t.getUniqueKey())) {
            System.out.println("[SERVER IDEMPOTENT] Kunci unik transaksi '" + t.getUniqueKey() +
                               "' sudah terdaftar. Mengabaikan duplikasi pengiriman!");
            return false; // Berhasil dicegah dari duplikasi!
        }

        // Simpan ke memori server
        processedKeys.add(t.getUniqueKey());
        serverTransactions.put(t.getNoTransaksi(), t);

        // Jika terhubung ke Database MySQL, simpan secara asinkron / persisten
        simpanKeDatabase(t);

        System.out.println("[SERVER SYNC] Transaksi " + t.getNoTransaksi() + " berhasil disinkronisasi ke server.");
        return true;
    }

    private void simpanKeDatabase(Transaksi t) {
        Connection conn = Koneksi.getKoneksi();
        if (conn == null) {
            return; // Mode offline / DB belum aktif, tetap aman di memori & file antrean
        }

        try {
            conn.setAutoCommit(false);

            // Cek idempotensi di database terlebih dahulu (karena trigger tg_transaksi_bu melarang UPDATE)
            String sqlCheck = "SELECT id FROM transaksi WHERE kunci_idempoten = ? OR no_transaksi = ? LIMIT 1";
            try (PreparedStatement psCheck = conn.prepareStatement(sqlCheck)) {
                psCheck.setString(1, t.getUniqueKey());
                psCheck.setString(2, t.getNoTransaksi());
                try (ResultSet rsCheck = psCheck.executeQuery()) {
                    if (rsCheck.next()) {
                        conn.rollback();
                        return; // Sudah tersimpan di DB, hindari duplikasi
                    }
                }
            }

            // Tentukan shift_id (INT) yang valid di tabel shift
            int shiftId = t.getDbShiftId();
            if (shiftId <= 0) {
                try (Statement stShift = conn.createStatement();
                     ResultSet rsShift = stShift.executeQuery("SELECT id FROM shift ORDER BY terkunci ASC, id DESC LIMIT 1")) {
                    if (rsShift.next()) {
                        shiftId = rsShift.getInt("id");
                    }
                }
            }
            if (shiftId <= 0) {
                shiftId = 1;
            }

            // Konversi metode bayar ke enum ('tunai','qris','transfer')
            String rawMetode = (t.getPembayaran() != null) ? t.getPembayaran().getMetode().toLowerCase() : "tunai";
            String metodeDb = "tunai";
            if (rawMetode.contains("qris")) {
                metodeDb = "qris";
            } else if (rawMetode.contains("transfer")) {
                metodeDb = "transfer";
            }

            // Insert Transaksi ke tabel transaksi (sinar_mart)
            String sqlTrx = "INSERT INTO transaksi (no_transaksi, kunci_idempoten, shift_id, waktu, " +
                            "subtotal, diskon, total, metode_bayar, nominal_bayar, kembalian, status) " +
                            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'lunas')";
            int transaksiId = 0;
            try (PreparedStatement ps = conn.prepareStatement(sqlTrx, Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, t.getNoTransaksi());
                ps.setString(2, t.getUniqueKey());
                ps.setInt(3, shiftId);
                ps.setTimestamp(4, new Timestamp(t.getTanggal().getTime()));
                ps.setDouble(5, t.getSubtotal());
                ps.setDouble(6, t.getNominalDiskon());
                ps.setDouble(7, t.getTotalAkhir());
                ps.setString(8, metodeDb);
                double bayar = (t.getPembayaran() instanceof PembayaranTunai)
                    ? ((PembayaranTunai) t.getPembayaran()).getUangDiterima()
                    : t.getTotalAkhir();
                double kembali = (t.getPembayaran() instanceof PembayaranTunai)
                    ? ((PembayaranTunai) t.getPembayaran()).getKembalian()
                    : 0;
                ps.setDouble(9, bayar);
                ps.setDouble(10, kembali);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    if (keys.next()) {
                        transaksiId = keys.getInt(1);
                    }
                }
            }

            // Insert Detail Transaksi (trigger trg_t1_cek_stok & trg_t2_kurangi_stok berjalan otomatis)
            if (transaksiId > 0 && t.getItems() != null && !t.getItems().isEmpty()) {
                String sqlDetail = "INSERT INTO detail_transaksi (transaksi_id, kode_barang, jumlah, harga_satuan, harga_beli) " +
                                   "VALUES (?, ?, ?, ?, ?)";
                try (PreparedStatement psD = conn.prepareStatement(sqlDetail)) {
                    for (DetailTransaksi d : t.getItems()) {
                        psD.setInt(1, transaksiId);
                        psD.setString(2, d.getBarang().getKodeBarang());
                        psD.setInt(3, d.getJumlah());
                        psD.setDouble(4, d.getHargaSatuan());
                        psD.setDouble(5, d.getBarang().getHargaBeli());
                        psD.addBatch();
                    }
                    psD.executeBatch();
                }
            }

            conn.commit();
        } catch (SQLException ex) {
            try {
                conn.rollback();
            } catch (SQLException ignore) {}
            System.err.println("[DB SYNC WARNING] Gagal menyimpan ke DB: " + ex.getMessage());
        }
    }

    public boolean isOnline() { return online; }
    public void setOnline(boolean online) { this.online = online; }

    public boolean isKeyProcessed(String key) {
        return processedKeys.contains(key);
    }

    public int getJumlahTransaksiServer() {
        return serverTransactions.size();
    }

    public Map<String, Transaksi> getServerTransactions() {
        return serverTransactions;
    }

    public void reset() {
        processedKeys.clear();
        serverTransactions.clear();
        this.online = true;
    }
}
