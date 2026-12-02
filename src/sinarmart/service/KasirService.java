package sinarmart.service;

import sinarmart.database.Koneksi;
import sinarmart.model.*;

import java.security.MessageDigest;
import java.sql.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.Date;

/**
 * Service Layer Pusat Logika Bisnis Toko Sinar Mart
 * Memisahkan logika bisnis dari antarmuka pengguna (GUI).
 */
public class KasirService {
    private static KasirService instance;

    private final Map<String, Barang> catalogBarang = new LinkedHashMap<>();
    private final List<Shift> riwayatShift = new ArrayList<>();
    private Shift shiftAktif = null;
    private int counterTransaksiHariIni = 0;
    private String tanggalCounter = "";
    private int counterShiftHariIni = 0;
    private int currentUserId = 2; // Default Rina (id=2)

    private final LayananServer server = LayananServer.getInstance();
    private final AntreanKirim antreanKirim = AntreanKirim.getInstance();

    public static synchronized KasirService getInstance() {
        if (instance == null) {
            instance = new KasirService();
        }
        return instance;
    }

    public KasirService() {
        inisialisasiKatalogAwal();
        muatBarangDariDatabase();
    }

    private void inisialisasiKatalogAwal() {
        // Data default sesuai kasus Sinar Mart (kode B001-B010 sesuai database sinar_mart)
        tambahKatalog(new Barang("B001", "Beras 5 kg", "Sembako", "kantong", 62000, 68000, 38, 10, true));
        tambahKatalog(new Barang("B002", "Minyak 1 L", "Sembako", "botol", 16000, 18000, 60, 15, true));
        tambahKatalog(new Barang("B003", "Teh Botol", "Minuman", "botol", 3800, 5000, 116, 24, true));
        tambahKatalog(new Barang("B004", "Air Mineral 600 ml", "Minuman", "botol", 2000, 3000, 32, 24, true));
        tambahKatalog(new Barang("B005", "Gula 1 kg", "Sembako", "kantong", 14000, 16000, 8, 12, true)); // Stok di bawah minimum
        tambahKatalog(new Barang("B006", "Mie Instan Goreng", "Makanan Ringan", "bungkus", 2800, 3500, 80, 15, true));
        tambahKatalog(new Barang("B007", "Sabun Mandi 85g", "Perlengkapan Mandi", "buah", 4000, 5500, 15, 5, true));
        tambahKatalog(new Barang("B008", "Shampoo 170ml", "Perlengkapan Mandi", "botol", 19000, 24000, 12, 4, true));
        tambahKatalog(new Barang("B009", "Kopi Bubuk 150g", "Minuman", "bungkus", 9500, 12500, 22, 6, true));
        tambahKatalog(new Barang("B010", "Pasta Gigi 120g", "Perlengkapan Mandi", "tube", 11000, 14500, 18, 5, true));
    }

    private void tambahKatalog(Barang b) {
        catalogBarang.put(b.getKodeBarang().toUpperCase(), b);
    }

    public void muatBarangDariDatabase() {
        Connection conn = Koneksi.getKoneksi();
        if (conn == null) return;

        String sql = "SELECT kode, nama, kategori, satuan, harga_beli, harga_jual, stok, stok_minimum, aktif FROM barang";
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            Map<String, Barang> dbItems = new LinkedHashMap<>();
            while (rs.next()) {
                Barang b = new Barang(
                    rs.getString("kode"),
                    rs.getString("nama"),
                    rs.getString("kategori"),
                    rs.getString("satuan"),
                    rs.getDouble("harga_beli"),
                    rs.getDouble("harga_jual"),
                    rs.getInt("stok"),
                    rs.getInt("stok_minimum"),
                    rs.getBoolean("aktif")
                );
                dbItems.put(b.getKodeBarang().toUpperCase(), b);
            }
            if (!dbItems.isEmpty()) {
                catalogBarang.clear();
                catalogBarang.putAll(dbItems);
            }
        } catch (SQLException e) {
            System.err.println("[SERVICE] Info DB barang: " + e.getMessage());
        }
    }

    // ==========================================
    // LOGIKA AUTENTIKASI PENGGUNA
    // ==========================================
    public static class UserInfo {
        public int id;
        public String username;
        public String nama;
        public String role;

        public UserInfo(int id, String username, String nama, String role) {
            this.id = id;
            this.username = username;
            this.nama = nama;
            this.role = role;
        }
    }

    private String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(input.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hexString = new StringBuilder();
            for (byte b : hash) {
                String hex = Integer.toHexString(0xff & b);
                if (hex.length() == 1) hexString.append('0');
                hexString.append(hex);
            }
            return hexString.toString();
        } catch (Exception e) {
            return input;
        }
    }

    public UserInfo login(String username, String password) {
        // Cek database terlebih dahulu jika online (tabel pengguna di sinar_mart)
        Connection conn = Koneksi.getKoneksi();
        if (conn != null) {
            String sql = "SELECT id, nama, username, password_hash, peran FROM pengguna WHERE username = ? AND aktif = 1";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, username);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        String dbHash = rs.getString("password_hash");
                        String inputHash = sha256(password);
                        if (dbHash != null && (dbHash.equalsIgnoreCase(inputHash) || dbHash.equals(password))) {
                            int uid = rs.getInt("id");
                            this.currentUserId = uid;
                            return new UserInfo(
                                uid,
                                rs.getString("username"),
                                rs.getString("nama"),
                                rs.getString("peran")
                            );
                        }
                    }
                }
            } catch (SQLException ex) {
                System.err.println("[LOGIN DB INFO] " + ex.getMessage());
            }
        }

        // Fallback akun default jika DB belum aktif atau kredensial default dipakai
        if ("rina".equalsIgnoreCase(username) && "kasir123".equals(password)) {
            this.currentUserId = 2;
            return new UserInfo(2, "rina", "Rina", "kasir");
        } else if ("agus".equalsIgnoreCase(username) && "admin123".equals(password)) {
            this.currentUserId = 3;
            return new UserInfo(3, "agus", "Agus Gudang", "admin_gudang");
        } else if ("budi".equalsIgnoreCase(username) && "pemilik123".equals(password)) {
            this.currentUserId = 1;
            return new UserInfo(1, "budi", "Budi Santoso", "pemilik");
        }

        return null;
    }

    // ==========================================
    // LOGIKA SHIFT KASIR
    // ==========================================
    public synchronized Shift bukaShift(String kasir, double modalAwal) {
        // Aturan Bisnis 9: Satu kasir hanya boleh memiliki satu shift terbuka pada satu waktu
        if (shiftAktif != null && "OPEN".equalsIgnoreCase(shiftAktif.getStatus())) {
            if (shiftAktif.getKasir().equalsIgnoreCase(kasir)) {
                throw new IllegalStateException(
                    "Kasir '" + kasir + "' sudah memiliki shift yang masih TERBUKA (" +
                    shiftAktif.getIdShift() + "). Tutup shift lama terlebih dahulu!"
                );
            } else {
                throw new IllegalStateException(
                    "Masih ada shift terbuka oleh kasir '" + shiftAktif.getKasir() +
                    "'. Harap tutup shift tersebut sebelum membuka shift baru!"
                );
            }
        }

        String idShift = generateIdShift();
        Shift baru = new Shift(idShift, kasir, modalAwal);
        this.shiftAktif = baru;
        this.riwayatShift.add(baru);

        // Simpan ke DB jika ada koneksi
        simpanShiftKeDatabase(baru);

        return baru;
    }

    public synchronized void tutupShift(double uangFisikLaci) {
        if (shiftAktif == null || !"OPEN".equalsIgnoreCase(shiftAktif.getStatus())) {
            throw new IllegalStateException("Tidak ada shift aktif yang terbuka untuk ditutup!");
        }

        shiftAktif.tutupShift(uangFisikLaci);
        updateShiftKeDatabase(shiftAktif);
    }

    public Shift getShiftAktif() {
        return shiftAktif;
    }

    public List<Shift> getRiwayatShift() {
        return riwayatShift;
    }

    private void simpanShiftKeDatabase(Shift s) {
        Connection conn = Koneksi.getKoneksi();
        if (conn == null) return;

        int kasirId = this.currentUserId;
        try (PreparedStatement psUser = conn.prepareStatement(
                "SELECT id FROM pengguna WHERE nama = ? OR username = ? LIMIT 1")) {
            psUser.setString(1, s.getKasir());
            psUser.setString(2, s.getKasir());
            try (ResultSet rs = psUser.executeQuery()) {
                if (rs.next()) {
                    kasirId = rs.getInt("id");
                }
            }
        } catch (SQLException ignore) {}

        s.setKasirId(kasirId);
        String sql = "INSERT INTO shift (kasir_id, waktu_buka, modal_awal, terkunci) VALUES (?, ?, ?, 0)";
        try (PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, kasirId);
            ps.setTimestamp(2, new Timestamp(s.getWaktuBuka().getTime()));
            ps.setDouble(3, s.getModalAwal());
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    s.setDbShiftId(keys.getInt(1));
                }
            }
        } catch (SQLException ex) {
            System.err.println("[SHIFT DB INFO] " + ex.getMessage());
        }
    }

    private void updateShiftKeDatabase(Shift s) {
        Connection conn = Koneksi.getKoneksi();
        if (conn == null || s.getDbShiftId() <= 0) return;
        String sql = "UPDATE shift SET waktu_tutup=?, uang_fisik=?, selisih=?, terkunci=1 WHERE id=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setTimestamp(1, new Timestamp(s.getWaktuTutup().getTime()));
            ps.setDouble(2, s.getUangFisikLaci());
            ps.setDouble(3, s.getSelisih());
            ps.setInt(4, s.getDbShiftId());
            ps.executeUpdate();
        } catch (SQLException ex) {
            System.err.println("[SHIFT DB INFO] " + ex.getMessage());
        }
    }

    // ==========================================
    // LOGIKA PENOMORAN TRANSAKSI OTOMATIS
    // ==========================================
    public synchronized String generateNoTransaksi() {
        // Aturan Bisnis 5: Nomor transaksi otomatis dan berurutan: TRX-yyyymmdd-nnnn
        SimpleDateFormat sdf = new SimpleDateFormat("yyyyMMdd");
        String today = sdf.format(new Date());
        String prefix = "TRX-" + today + "-";

        if (!today.equals(tanggalCounter)) {
            tanggalCounter = today;
            counterTransaksiHariIni = 0;
            // Sinkronkan counter dari riwayat transaksi yang ada
            if (antreanKirim != null && antreanKirim.getDaftarTransaksi() != null) {
                for (Transaksi t : antreanKirim.getDaftarTransaksi()) {
                    if (t.getNoTransaksi() != null && t.getNoTransaksi().startsWith(prefix)) {
                        try {
                            String seqStr = t.getNoTransaksi().substring(prefix.length());
                            int seq = Integer.parseInt(seqStr);
                            if (seq > counterTransaksiHariIni) {
                                counterTransaksiHariIni = seq;
                            }
                        } catch (Exception ignore) {}
                    }
                }
            }
        }

        counterTransaksiHariIni++;
        return String.format("TRX-%s-%04d", today, counterTransaksiHariIni);
    }

    public synchronized String generateIdShift() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyyMMdd");
        String today = sdf.format(new Date());
        counterShiftHariIni++;
        return String.format("SFT-%s-%04d", today, counterShiftHariIni);
    }

    // ==========================================
    // LOGIKA TRANSAKSI PENJUALAN
    // ==========================================
    public Transaksi buatTransaksiBaru(String kasir) {
        if (shiftAktif == null || !"OPEN".equalsIgnoreCase(shiftAktif.getStatus())) {
            throw new IllegalStateException("Kasir belum membuka shift! Silakan buka shift terlebih dahulu.");
        }
        String noTrx = generateNoTransaksi();
        Transaksi t = new Transaksi(noTrx, kasir, shiftAktif.getIdShift());
        t.setDbShiftId(shiftAktif.getDbShiftId());
        return t;
    }

    public void selesaikanTransaksi(Transaksi t, Pembayaran p) {
        if (t == null) {
            throw new IllegalArgumentException("Transaksi tidak valid!");
        }

        // Proses pembayaran dan pengurangan stok
        t.prosesPembayaran(p);

        // Catat ke shift aktif
        if (shiftAktif != null && "OPEN".equalsIgnoreCase(shiftAktif.getStatus())) {
            shiftAktif.catatTransaksi(t);
        }

        // Simpan ke antrean lokal offline
        antreanKirim.tambahAntrean(t);

        // Upayakan pengiriman ke server
        if (server.isOnline()) {
            try {
                boolean baru = server.kirimTransaksi(t);
                t.setStatusKirim("TERKIRIM");
                System.out.println("[TRANSAKSI SELESAI] " + t.getNoTransaksi() + " langsung terkirim ke server (Baru: " + baru + ")");
            } catch (Exception ex) {
                t.setStatusKirim("PENDING");
                System.err.println("[TRANSAKSI SELESAI] Jaringan terputus, disimpan ke antrean offline: " + ex.getMessage());
            }
        } else {
            t.setStatusKirim("PENDING");
            System.out.println("[TRANSAKSI SELESAI] Server offline, " + t.getNoTransaksi() + " tersimpan di antrean offline.");
        }
    }

    // ==========================================
    // PENGELOLAAN BARANG
    // ==========================================
    public Barang getBarang(String kode) {
        return catalogBarang.get(kode.toUpperCase());
    }

    public List<Barang> getSemuaBarang() {
        return new ArrayList<>(catalogBarang.values());
    }

    public List<Barang> cariBarang(String keyword) {
        List<Barang> hasil = new ArrayList<>();
        if (keyword == null || keyword.trim().isEmpty()) {
            return getSemuaBarang();
        }
        String kw = keyword.toLowerCase().trim();
        for (Barang b : catalogBarang.values()) {
            if (b.getKodeBarang().toLowerCase().contains(kw) ||
                b.getNamaBarang().toLowerCase().contains(kw) ||
                b.getKategori().toLowerCase().contains(kw)) {
                hasil.add(b);
            }
        }
        return hasil;
    }

    public List<Barang> getBarangStokMenipis() {
        List<Barang> list = new ArrayList<>();
        for (Barang b : catalogBarang.values()) {
            if (b.isDibawahStokMin()) {
                list.add(b);
            }
        }
        return list;
    }

    public void simpanBarang(Barang b) {
        // Simpan ke memori
        catalogBarang.put(b.getKodeBarang().toUpperCase(), b);

        // Simpan ke database jika online (tabel barang di sinar_mart)
        Connection conn = Koneksi.getKoneksi();
        if (conn != null) {
            String sql = "INSERT INTO barang (kode, nama, kategori, satuan, harga_beli, harga_jual, stok, stok_minimum, aktif) " +
                         "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) " +
                         "ON DUPLICATE KEY UPDATE nama=VALUES(nama), kategori=VALUES(kategori), " +
                         "satuan=VALUES(satuan), harga_beli=VALUES(harga_beli), harga_jual=VALUES(harga_jual), " +
                         "stok=VALUES(stok), stok_minimum=VALUES(stok_minimum), aktif=VALUES(aktif)";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, b.getKodeBarang());
                ps.setString(2, b.getNamaBarang());
                ps.setString(3, b.getKategori());
                ps.setString(4, b.getSatuan());
                ps.setDouble(5, b.getHargaBeli());
                ps.setDouble(6, b.getHargaJual());
                ps.setInt(7, b.getStok());
                ps.setInt(8, b.getStokMin());
                ps.setBoolean(9, b.isAktif());
                ps.executeUpdate();
            } catch (SQLException ex) {
                System.err.println("[SERVICE] Gagal menyimpan barang ke DB: " + ex.getMessage());
            }
        }
    }

    public LayananServer getServer() { return server; }
    public AntreanKirim getAntreanKirim() { return antreanKirim; }
}
