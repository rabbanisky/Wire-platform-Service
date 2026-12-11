package com.wireplatform.verification;

import com.wireplatform.verification.Models.Customer;
import com.wireplatform.verification.Models.Location;
import com.wireplatform.verification.Models.SimulatedTxn;
import java.math.BigDecimal;
import java.util.List;

/**
 * Versioned seed for wire-verification (replaces the Python data/*.json files). All customers are synthetic;
 * SINs in the 000- range are never issued. Applied once per database by {@link SeedRunner}.
 */
final class SeedData {

    static final String CHANGE_ID = "001-customers-and-scenarios";

    private SeedData() {
    }

    static final List<Customer> CUSTOMERS = List.of(
            c("C1001", "Aisha Rahman", "412 17 Ave SW, Calgary, AB T2S 0A1", "000-100-101", "Calgary", 15000),
            c("C1002", "Marc Tremblay", "88 Rue Sherbrooke O, Montréal, QC H2X 1X3", "000-100-102", "Montréal", 25000),
            c("C1003", "Priya Nair", "150 King St W, Toronto, ON M5H 1J9", "000-100-103", "Toronto", 20000),
            c("C1004", "Liam O'Connor", "900 W Georgia St, Vancouver, BC V6C 2W6", "000-100-104", "Vancouver", 10000),
            c("C1005", "Sofia Martinez", "10025 Jasper Ave, Edmonton, AB T5J 1S6", "000-100-105", "Edmonton", 12000),
            c("C1006", "Wei Zhang", "205 8 Ave SE, Calgary, AB T2G 0K9", "000-100-106", "Calgary", 30000),
            c("C1007", "Hannah Fischer", "360 Main St, Winnipeg, MB R3C 4G1", "000-100-107", "Winnipeg", 8000),
            c("C1008", "Omar Haddad", "45 O'Connor St, Ottawa, ON K1P 1A4", "000-100-108", "Ottawa", 18000));

    static final List<SimulatedTxn> SCENARIOS = List.of(
            t("T-0001", "C1001", "2500", "Calgary", "CA", "2026-12-08T10:15:00-07:00", "Normal domestic daytime wire"),
            t("T-0002", "C1002", "18000", "Montréal", "CA", "2026-12-08T14:05:00-05:00", "Large but within limit"),
            t("T-0003", "C1003", "7200", "Dubai", "AE", "2026-12-08T03:20:00+04:00", "Foreign location at night -> review"),
            t("T-0004", "C1004", "4000", "Pyongyang", "KP", "2026-12-08T12:00:00+09:00", "High-risk jurisdiction -> decline"),
            t("T-0005", "C1005", "75000", "Edmonton", "CA", "2026-12-08T09:30:00-07:00", "Above bank hard limit -> decline"),
            t("T-0006", "C1006", "9500", "Calgary", "CA", "2026-12-08T11:00:00-07:00", "Structuring pattern 1 of 3"),
            t("T-0007", "C1006", "9800", "Calgary", "CA", "2026-12-08T13:30:00-07:00", "Structuring pattern 2 of 3"),
            t("T-0008", "C1006", "9900", "Calgary", "CA", "2026-12-08T16:45:00-07:00",
                    "Passes verification, rejected by clearance"),
            t("T-0009", "C9999", "1000", "Calgary", "CA", "2026-12-08T10:00:00-07:00", "Unknown customer -> decline"),
            t("T-0010", "C1007", "9000", "Winnipeg", "CA", "2026-12-08T09:00:00-06:00", "Over personal wire limit -> review"),
            t("T-0011", "C1008", "6000", "London", "GB", "2026-12-08T15:10:00+00:00",
                    "Travelling customer, daytime -> approve"));

    private static Customer c(String id, String name, String addr, String sin, String city, int limit) {
        return new Customer(id, name, addr, sin, city, "CA", BigDecimal.valueOf(limit));
    }

    private static SimulatedTxn t(String id, String cid, String amount, String city, String country, String ts,
                                  String scenario) {
        return new SimulatedTxn(id, cid, new BigDecimal(amount).setScale(1), "CAD", new Location(city, country), ts,
                scenario);
    }
}
