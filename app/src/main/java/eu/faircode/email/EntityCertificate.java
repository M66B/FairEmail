package eu.faircode.email;

/*
    This file is part of FairEmail.

    FairEmail is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    FairEmail is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with FairEmail.  If not, see <http://www.gnu.org/licenses/>.

    Copyright 2018-2026 by Marcel Bokhorst (M66B)
*/

import android.text.TextUtils;
import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

import org.bouncycastle.asn1.ASN1Encodable;
import org.bouncycastle.asn1.ASN1InputStream;
import org.bouncycastle.asn1.DEROctetString;
import org.bouncycastle.asn1.DERUTF8String;
import org.bouncycastle.asn1.DLSequence;
import org.bouncycastle.asn1.DLTaggedObject;
import org.bouncycastle.asn1.x500.AttributeTypeAndValue;
import org.bouncycastle.asn1.x500.RDN;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x500.style.BCStyle;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.SubjectKeyIdentifier;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import javax.security.auth.x500.X500Principal;

@Entity(
        tableName = EntityCertificate.TABLE_NAME,
        foreignKeys = {
        },
        indices = {
                @Index(value = {"fingerprint", "email"}, unique = true),
                @Index(value = {"email"}),
        }
)
public class EntityCertificate {
    static final String TABLE_NAME = "certificate";

    @PrimaryKey(autoGenerate = true)
    public Long id;
    @NonNull
    public String fingerprint;
    @NonNull
    public boolean intermediate;
    @NonNull
    public String email;
    public String subject;
    public Long after;
    public Long before;
    @NonNull
    public String data;

    static EntityCertificate from(X509Certificate certificate, String email) throws CertificateEncodingException, NoSuchAlgorithmException {
        return from(certificate, false, email);
    }

    static EntityCertificate from(X509Certificate certificate, boolean intermediate, String email) throws CertificateEncodingException, NoSuchAlgorithmException {
        EntityCertificate record = new EntityCertificate();
        record.fingerprint = getFingerprintSha256(certificate);
        record.intermediate = intermediate;
        record.email = email;
        record.subject = getSubject(certificate);

        Date after = certificate.getNotBefore();
        Date before = certificate.getNotAfter();

        record.after = (after == null ? null : after.getTime());
        record.before = (before == null ? null : before.getTime());

        record.data = Base64.encodeToString(certificate.getEncoded(), Base64.NO_WRAP);

        return record;
    }

    X509Certificate getCertificate() throws CertificateException {
        byte[] encoded = Base64.decode(this.data, Base64.NO_WRAP);
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(encoded));
    }

    String getSigAlgName() {
        StringBuilder sb = new StringBuilder();
        try {
            X509Certificate cert = getCertificate();
            sb.append(cert.getSigAlgName());
            PublicKey pubkey = cert.getPublicKey();
            if (pubkey instanceof RSAPublicKey)
                sb.append(((RSAPublicKey) pubkey).getModulus().bitLength());
        } catch (Throwable ex) {
            Log.w(ex);
        }
        return (sb.length() == 0 ? null : sb.toString());
    }

    List<String> getKeyUsage() {
        List<String> result = new ArrayList<>();
        try {
            X509Certificate cert = getCertificate();
            boolean[] usage = cert.getKeyUsage();
            if (usage == null)
                return result;
            if (usage.length > 0 && usage[0])
                result.add("digitalSignature");
            if (usage.length > 1 && usage[1])
                result.add("nonRepudiation");
            if (usage.length > 2 && usage[2])
                result.add("keyEncipherment");
            if (usage.length > 3 && usage[3])
                result.add("dataEncipherment");
            if (usage.length > 4 && usage[4])
                result.add("keyAgreement");
            if (usage.length > 5 && usage[5])
                result.add("keyCertSign");
            if (usage.length > 6 && usage[6])
                result.add("cRLSign");
            if (usage.length > 7 && usage[7])
                result.add("encipherOnly");
            if (usage.length > 8 && usage[8])
                result.add("decipherOnly");
        } catch (Throwable ex) {
            Log.e(ex);
        }
        return result;
    }

    Boolean isSelfSigned() {
        try {
            X509Certificate cert = getCertificate();
            return (cert.getIssuerX500Principal().equals(cert.getSubjectX500Principal()));
        } catch (Throwable ex) {
            Log.e(ex);
            return null;
        }
    }

    String getPem() throws CertificateException, IOException {
        StringWriter writer = new StringWriter();
        JcaPEMWriter pemWriter = new JcaPEMWriter(writer);
        pemWriter.writeObject(getCertificate());
        pemWriter.flush();
        pemWriter.close();
        return writer.toString();
    }

    boolean isExpired() {
        return isExpired(null);
    }

    boolean isExpired(Date date) {
        if (date == null)
            date = new Date();
        long now = date.getTime();
        return ((this.after != null && now <= this.after) || (this.before != null && now > this.before));
    }

    static String getFingerprintSha256(X509Certificate certificate) throws CertificateEncodingException, NoSuchAlgorithmException {
        return Helper.sha256(certificate.getEncoded());
    }

    static String getFingerprintSha1(X509Certificate certificate) throws CertificateEncodingException, NoSuchAlgorithmException {
        return Helper.sha1(certificate.getEncoded());
    }

    static String getKeyId(X509Certificate certificate) {
        try {
            byte[] extension = certificate.getExtensionValue(Extension.subjectKeyIdentifier.getId());
            if (extension == null)
                return null;
            byte[] bytes = DEROctetString.getInstance(extension).getOctets();
            SubjectKeyIdentifier keyId = SubjectKeyIdentifier.getInstance(bytes);
            return Helper.hex(keyId.getKeyIdentifier());
        } catch (Throwable ex) {
            Log.e(ex);
            return null;
        }
    }

    static String getKeyFingerprint(X509Certificate certificate) {
        if (certificate == null)
            return null;
        try {
            String keyId = getKeyId(certificate);
            String fingerPrint = getFingerprintSha1(certificate);
            return fingerPrint + (keyId == null ? "" : "/" + keyId);
        } catch (Throwable ex) {
            Log.e(ex);
            return null;
        }
    }

    static String getSubject(X509Certificate certificate) {
        return certificate.getSubjectX500Principal().getName(X500Principal.RFC2253);
    }

    static boolean sameCaKey(X509Certificate a, X509Certificate b) {
        return (a.getSubjectX500Principal().equals(b.getSubjectX500Principal()) &&
                Arrays.equals(a.getPublicKey().getEncoded(), b.getPublicKey().getEncoded()));
    }

    static List<String> getEmailAddresses(X509Certificate certificate) {
        List<String> result = new ArrayList<>();

        try {
            Collection<List<?>> altNames = certificate.getSubjectAlternativeNames();
            if (altNames != null)
                for (List altName : altNames)
                    if (altName.get(0).equals(GeneralName.rfc822Name)) {
                        if (altName.get(1) instanceof String)
                            result.add(MessageHelper.fromPunyCode((String) altName.get(1)));
                    } else if (altName.get(0).equals(GeneralName.otherName)) {
                        if (altName.get(1) instanceof byte[])
                            try {
                                ASN1InputStream decoder = new ASN1InputStream((byte[]) altName.get(1));
                                DLTaggedObject encoded = (DLTaggedObject) decoder.readObject();
                                String otherName = DERUTF8String.getInstance(
                                        ((DLTaggedObject) ((DLSequence) encoded.getBaseObject())
                                                .getObjectAt(1)).getBaseObject()).getString();
                                int at = otherName.indexOf('@');
                                int dot = otherName.lastIndexOf('.');
                                if (at >= 0 && dot > at) // UTF-8 accepted, so basic test only
                                    result.add(MessageHelper.fromPunyCode(otherName));
                                else
                                    Log.w("Ignoring otherName=" + otherName);
                            } catch (Throwable ex) {
                                Log.w(ex);
                            }
                    } else
                        Log.i("Alt type=" + altName.get(0) + " data=" + altName.get(1));
        } catch (CertificateParsingException ex) {
            Log.e(ex);
        }

        try {
            X500Name name = new JcaX509CertificateHolder(certificate).getSubject();
            if (name != null) {
                List<RDN> rdns = new ArrayList<>();
                rdns.addAll(Arrays.asList(name.getRDNs(BCStyle.CN)));
                rdns.addAll(Arrays.asList(name.getRDNs(BCStyle.EmailAddress)));
                for (RDN rdn : rdns) {
                    if (rdn == null)
                        continue;
                    for (AttributeTypeAndValue tv : rdn.getTypesAndValues()) {
                        ASN1Encodable enc = tv.getValue();
                        if (enc == null)
                            continue;
                        String email = enc.toString().toLowerCase(Locale.ROOT);
                        if (result.contains(email))
                            continue;
                        if (!Helper.EMAIL_ADDRESS.matcher(email).matches())
                            continue;
                        result.add(MessageHelper.fromPunyCode(email));
                    }
                }
            }
        } catch (Throwable ex) {
            Log.e(ex);
        }

        return result;
    }

    static List<String> getDnsNames(X509Certificate certificate) throws CertificateParsingException {
        // org.apache.http.conn.ssl.StrictHostnameVerifier
        List<String> result = new ArrayList<>();

        Collection<List<?>> altNames = certificate.getSubjectAlternativeNames();
        boolean hasDnsName = false;
        if (altNames != null)
            for (List altName : altNames)
                try {
                    if (altName.get(0).equals(GeneralName.dNSName)) {
                        hasDnsName = true;
                        if (altName.get(1) instanceof String)
                            result.add((String) altName.get(1));
                    } else if (altName.get(0).equals(GeneralName.iPAddress))
                        if (altName.get(1) instanceof String)
                            result.add((String) altName.get(1));
                        else {
                            Object val = altName.get(1);
                            Log.e("GeneralName.iPAddress type=" + (val == null ? null : val.getClass()));
                        }
                } catch (Throwable ex) {
                    Log.e(ex);
                }

        // Legacy certificates may identify the server by CN instead of a DNS SAN.
        if (!hasDnsName)
            try {
                X500Name subject = new JcaX509CertificateHolder(certificate).getSubject();
                if (subject != null)
                    for (RDN rdn : subject.getRDNs(BCStyle.CN))
                        for (AttributeTypeAndValue tv : rdn.getTypesAndValues()) {
                            String name = tv.getValue().toString();
                            if (!TextUtils.isEmpty(name))
                                result.add(name);
                        }
            } catch (CertificateException ex) {
                Log.w(ex);
            }

        return result;
    }

    static boolean matches(String server, List<String> names) {
        for (String name : names)
            if (matches(server, name)) {
                Log.i("Trusted server=" + server + " name=" + name);
                return true;
            }
        return false;
    }

    private static boolean matches(String server, String name) {
        if (name.startsWith("*.")) {
            // Wildcard certificate
            String domain = name.substring(2);
            if (TextUtils.isEmpty(domain))
                return false;

            int dot = server.indexOf(".");
            if (dot < 0)
                return false;

            String cdomain = server.substring(dot + 1);
            if (TextUtils.isEmpty(cdomain))
                return false;

            return domain.equalsIgnoreCase(cdomain);
        } else
            return server.equalsIgnoreCase(name);
    }

    public JSONObject toJSON() throws JSONException {
        JSONObject json = new JSONObject();
        json.put("id", id);
        json.put("intermediate", intermediate);
        json.put("email", email);
        json.put("data", data);
        return json;
    }

    public static EntityCertificate fromJSON(JSONObject json) throws JSONException, CertificateException, NoSuchAlgorithmException {
        EntityCertificate certificate = new EntityCertificate();
        // id
        certificate.intermediate = json.optBoolean("intermediate");
        certificate.email = json.getString("email");
        certificate.data = json.getString("data");

        X509Certificate cert = certificate.getCertificate();
        certificate.fingerprint = getFingerprintSha256(cert);
        certificate.subject = getSubject(cert);

        Date after = cert.getNotBefore();
        Date before = cert.getNotAfter();

        certificate.after = (after == null ? null : after.getTime());
        certificate.before = (before == null ? null : before.getTime());

        return certificate;
    }

    @Override
    public boolean equals(Object obj) {
        if (obj instanceof EntityCertificate) {
            EntityCertificate other = (EntityCertificate) obj;
            return (this.fingerprint.equals(other.fingerprint) &&
                    this.intermediate == other.intermediate &&
                    Objects.equals(this.email, other.email) &&
                    Objects.equals(this.subject, other.subject));
        } else
            return false;
    }
}
