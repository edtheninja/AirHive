# AirHive India catalog

## Provenance

Retrieved 2026-12-30. The catalog is bundled for offline review. Importing it makes no external data requests.

* [OurAirports India export](https://ourairports.com/countries/IN/airports.csv) supplies the IATA, ICAO, name, municipality, latitude and longitude columns, in that order, in `backend/src/main/resources/provision/india.psv`. The [publisher's data terms](https://ourairports.com/data/) release the data into the public domain without a guarantee of accuracy. This community inventory is unsuitable for navigation. The selection uses Indian, non-closed entries with both codes. Use the ICAO field, which can differ from the export's internal identifier. Goa uses Dabolim (GOI), for example, and the municipality may differ from the city served.
* The [FAA Aircraft Characteristics Database](https://www.faa.gov/airports/engineering/aircraft_char_database) and its [spreadsheet](https://www.faa.gov/airports/engineering/aircraft_char_database/aircraft_data) were used to check manufacturer, model family and aircraft designator. Only individual facts and normalized model labels are included. No FAA workbook, illustrations or manufacturer tables are redistributed. No blanket license for third-party material is assumed. Recheck applicable terms before incorporating additional material.

The 25 stations are DEL, BOM, BLR, HYD, MAA, CCU, LKO, PNQ, AMD, JAI, COK, GOI, IXC, VNS, PAT, GAU, BBI, IDR, NAG, SXR, DED, ATQ, IXR, RPR and CJB. Country is India. Coordinates support distance calculation only. V4 lacks coordinate and time zone columns. ACTIVE means available in the AirHive catalog. It makes no assertion about today's airport operations. Terminal count zero denotes unknown in this import.

## AirHive layout assumptions

These passenger and crew counts are fictional planning choices. Do not use them as operating limits, certification data or minimum staffing levels.

| Code | Model | Seats | Crew |
| --- | --- | ---: | ---: |
| A20N | Airbus A320neo | 180 | 6 |
| A21N | Airbus A321neo | 210 | 7 |
| B38M | Boeing 737 MAX 8 | 174 | 6 |
| A359 | Airbus A350-900 | 300 | 12 |
| B788 | Boeing 787-8 | 240 | 10 |
| B77W | Boeing 777-300ER | 340 | 14 |
| AT76 | ATR 72-600 | 70 | 4 |
| E190 | Embraer E190 | 96 | 4 |

The 48 proposed domestic sectors connect Delhi to each other station in both directions. Each distance is the rounded haversine distance in km using a 6,371 km radius. Block minutes are estimated as 35 + 5 × ceil(km / 60). These routes and times are planning examples. There is no commercial service, route authority or aircraft dispatch claim. Review proposed routes and assumed layouts before authorizing even a reference import.

## Disposable simulation

The demo adds 14 simulated registrations SIM-AH-101 through SIM-AH-114 across A20N, A21N and B38M. The last two are inactive with inspection orders and excluded from all rotations. The 42 fictional crew are unassigned. Each of 30 days has two Delhi return trips starting at 07:00 and 10:00 schedule time. Each return follows its outbound arrival by the configured turnaround. Day and slot determine the aircraft and airport pair independently of the start of the window. Keep station and fleet order stable between runs.

Flight keys use AH, eight calendar digits, slot 0 or 1 and leg 1 or 2. Two confirmed economy bookings on the first day's outbound flights each get a matching synthetic manifest entry. A SYSTEM notice goes to the importing admin. No user, password or token is part of either dataset. A new window adds uncovered dates and may add a new pair of bookings. It never expires earlier records. Reuse identical inputs for a repeat.

Phase 17 still needs recurring service and dated leg IDs, time zone and DST semantics, airport-specific turns, range and performance constraints, timed maintenance and crew assignments with qualification and rest checks. V4 has local timestamps, a globally unique flight number, textual work orders and no crew duty intervals. A booking has an owner and flight FK. Manifest links still rely on text and owner. Preserve legacy reconciliation until those links are migrated explicitly.
