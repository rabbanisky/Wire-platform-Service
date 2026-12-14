package com.wireplatform.uwt;

import com.wireplatform.uwt.WireModels.CreateWire;
import com.wireplatform.uwt.WireModels.Location;
import com.wireplatform.uwt.WireModels.Wire;
import java.math.BigDecimal;
import java.time.Instant;

/** Test data. */
final class Wires {

    private Wires() {
    }

    static CreateWire request(String id, String amount) {
        return new CreateWire(id, "C1001", new BigDecimal(amount), "CAD", new Location("Calgary", "CA"),
                "2026-12-08T10:15:00-07:00");
    }

    static Wire stored(String id, Instant at) {
        return new Wire(id, "C1001", new BigDecimal("10.00"), "CAD", new Location("Calgary", "CA"),
                "2026-12-08T10:15:00-07:00", WireModels.RECEIVED, "tester", 0, at, at, null, null, null, null, "test");
    }
}
