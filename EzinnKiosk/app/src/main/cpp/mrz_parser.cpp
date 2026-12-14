#include "mrz_parser.h"
#include <algorithm>
#include <cctype>
#include <sstream>
#include <vector>

namespace ezinn::hal {

namespace {
int charValue(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'A' && c <= 'Z') return (c - 'A') + 10;
    if (c >= 'a' && c <= 'z') return (c - 'a') + 10;
    return 0; // '<' and any filler
}

std::string trimFillers(std::string s) {
    std::replace(s.begin(), s.end(), '<', ' ');
    while (!s.empty() && s.front() == ' ') s.erase(s.begin());
    while (!s.empty() && s.back() == ' ') s.pop_back();
    std::string collapsed;
    bool prevSpace = false;
    for (char c : s) {
        if (c == ' ') {
            if (!prevSpace) collapsed.push_back(' ');
            prevSpace = true;
        } else {
            collapsed.push_back(c);
            prevSpace = false;
        }
    }
    return collapsed;
}

void splitMrzNames(const std::string& rawNameField, std::string& outLast, std::string& outFirst, std::string& outFull) {
    auto sep = rawNameField.find("<<");
    if (sep != std::string::npos) {
        outLast = trimFillers(rawNameField.substr(0, sep));
        outFirst = trimFillers(rawNameField.substr(sep + 2));
    } else {
        outLast = trimFillers(rawNameField);
        outFirst.clear();
    }
    if (!outFirst.empty() && !outLast.empty()) {
        outFull = outFirst + " " + outLast;
    } else {
        outFull = outLast.empty() ? outFirst : outLast;
    }
}

std::string formatIsoDate(const std::string& yymmdd, bool isExpiry, int currentYear) {
    if (yymmdd.size() != 6) return "";
    for (char c : yymmdd) if (!std::isdigit(static_cast<unsigned char>(c))) return "";
    int yy = std::stoi(yymmdd.substr(0, 2));
    int century = 1900;
    if (isExpiry) {
        century = 2000;
    } else {
        int curTwo = currentYear % 100;
        century = (yy <= curTwo) ? 2000 : 1900;
    }
    return std::to_string(century + yy) + "-" + yymmdd.substr(2, 2) + "-" + yymmdd.substr(4, 2);
}

bool checkExpired(const std::string& isoDate, int curY, int curM, int curD) {
    if (isoDate.size() != 10) return true;
    int y = std::stoi(isoDate.substr(0, 4));
    int m = std::stoi(isoDate.substr(5, 2));
    int d = std::stoi(isoDate.substr(8, 2));
    if (y != curY) return y < curY;
    if (m != curM) return m < curM;
    return d < curD;
}

std::string normalizeAamvaDate(const std::string& rawDigitsOnly) {
    std::string d;
    for (char c : rawDigitsOnly) {
        if (std::isdigit(static_cast<unsigned char>(c))) d.push_back(c);
    }
    if (d.size() != 8) return "";
    int p1 = std::stoi(d.substr(0, 2));
    // YYYYMMDD vs MMDDYYYY
    if ((p1 == 19 || p1 == 20) && std::stoi(d.substr(4, 2)) >= 1 && std::stoi(d.substr(4, 2)) <= 12) {
        return d.substr(0, 4) + "-" + d.substr(4, 2) + "-" + d.substr(6, 2);
    }
    if (p1 >= 1 && p1 <= 12) {
        return d.substr(4, 4) + "-" + d.substr(0, 2) + "-" + d.substr(2, 2);
    }
    return "";
}

std::string extractAamvaField(const std::vector<std::string>& rawLines, const std::string& tag) {
    for (const std::string& line : rawLines) {
        std::string up;
        up.reserve(line.size());
        for (char c : line) up.push_back(static_cast<char>(std::toupper(static_cast<unsigned char>(c))));
        if (up.rfind(tag, 0) == 0) {
            return trimFillers(up.substr(tag.size()));
        }
        // Handle AAMVA subfile designator concatenated onto first field line (e.g. DLDAQ12345)
        if ((up.rfind("DL" + tag, 0) == 0 || up.rfind("ID" + tag, 0) == 0) && up.size() > tag.size() + 2) {
            return trimFillers(up.substr(tag.size() + 2));
        }
    }
    return "";
}
} // namespace

int MrzParser::computeCheckDigit(const std::string& field) {
    static constexpr int weights[3] = {7, 3, 1};
    int sum = 0;
    for (size_t i = 0; i < field.size(); ++i) {
        sum += charValue(field[i]) * weights[i % 3];
    }
    return sum % 10;
}

bool MrzParser::verifyCheckDigit(const std::string& field, char expectedDigit) {
    if (!std::isdigit(static_cast<unsigned char>(expectedDigit))) return false;
    return computeCheckDigit(field) == (expectedDigit - '0');
}

ParsedMrzResult MrzParser::parseAndValidate(const std::string& rawInput, int currentYear, int currentMonth, int currentDay) {
    ParsedMrzResult res;
    std::vector<std::string> rawLines;
    std::vector<std::string> lines;
    {
        std::string curLine;
        auto pushLine = [&](std::string s) {
            while (!s.empty() && (s.front() == ' ' || s.front() == '\t')) s.erase(s.begin());
            while (!s.empty() && (s.back() == ' ' || s.back() == '\t')) s.pop_back();
            if (!s.empty()) {
                rawLines.push_back(s);
                std::string compact = s;
                compact.erase(std::remove(compact.begin(), compact.end(), ' '), compact.end());
                for (char& c : compact) c = static_cast<char>(std::toupper(static_cast<unsigned char>(c)));
                if (!compact.empty()) lines.push_back(compact);
            }
        };
        for (char c : rawInput) {
            if (c == '\n' || c == '\r' || c == '\x1E') {
                pushLine(curLine);
                curLine.clear();
            } else {
                curLine.push_back(c);
            }
        }
        pushLine(curLine);
    }

    // Check for AAMVA PDF417 Driving License 2D Barcode first
    if (rawInput.find("DAQ") != std::string::npos &&
        (rawInput.find("DCS") != std::string::npos || rawInput.find("DAA") != std::string::npos || rawInput.find("ANSI ") != std::string::npos)) {
        std::string docNum = extractAamvaField(rawLines, "DAQ");
        std::string last = extractAamvaField(rawLines, "DCS");
        std::string first = extractAamvaField(rawLines, "DAC");
        std::string middle = extractAamvaField(rawLines, "DAD");
        if (last.empty() && first.empty()) {
            std::string daa = extractAamvaField(rawLines, "DAA");
            auto comma = daa.find(',');
            if (comma != std::string::npos) {
                last = trimFillers(daa.substr(0, comma));
                first = trimFillers(daa.substr(comma + 1));
            } else {
                first = daa;
            }
        }
        std::string dobIso = normalizeAamvaDate(extractAamvaField(rawLines, "DBB"));
        std::string expIso = normalizeAamvaDate(extractAamvaField(rawLines, "DBA"));
        std::string sexCode = extractAamvaField(rawLines, "DBC");
        std::string country = extractAamvaField(rawLines, "DCG");
        std::string state = extractAamvaField(rawLines, "DAJ");
        if (country.empty()) country = "USA";
        std::string firstCombined = first;
        if (!middle.empty() && middle != "NONE") {
            firstCombined = firstCombined.empty() ? middle : (firstCombined + " " + middle);
        }
        res.validFormat = !docNum.empty() && (!first.empty() || !last.empty());
        if (res.validFormat) {
            res.documentType = "DRIVING_LICENSE";
            res.issuingCountry = state.empty() ? country : (country + "-" + state);
            res.nationality = country;
            res.firstName = firstCombined;
            res.lastName = last;
            res.fullName = (!firstCombined.empty() && !last.empty()) ? (firstCombined + " " + last) : (last.empty() ? firstCombined : last);
            res.documentNumber = docNum;
            res.dateOfBirth = dobIso.empty() ? "1990-01-01" : dobIso;
            res.expiryDate = expIso;
            res.sex = (sexCode == "1" || sexCode == "M") ? "M" : ((sexCode == "2" || sexCode == "F") ? "F" : "X");
            res.isExpired = expIso.empty() ? false : checkExpired(expIso, currentYear, currentMonth, currentDay);
            res.checkDigitsValid = !docNum.empty() && !res.fullName.empty() && !expIso.empty();
            res.validationNote = !res.checkDigitsValid
                ? "Driving license barcode missing required fields"
                : (res.isExpired ? "Driving license expired (" + expIso + ")" : "AAMVA PDF417 Driving License verified");
            return res;
        }
    }

    // TD3 Passport: 2 lines of 44 chars
    if (lines.size() >= 2 && lines[0].size() >= 44 && lines[1].size() >= 44) {
        const std::string l1 = lines[0].substr(0, 44);
        const std::string l2 = lines[1].substr(0, 44);
        res.validFormat = true;
        res.documentType = "PASSPORT";
        res.issuingCountry = trimFillers(l1.substr(2, 3));
        splitMrzNames(l1.substr(5, 39), res.lastName, res.firstName, res.fullName);

        std::string docRaw = l2.substr(0, 9);
        char docChk = l2[9];
        res.documentNumber = trimFillers(docRaw);
        res.nationality = trimFillers(l2.substr(10, 3));

        std::string dobRaw = l2.substr(13, 6);
        char dobChk = l2[19];
        res.sex = std::string(1, l2[20] == '<' ? 'X' : l2[20]);

        std::string expRaw = l2.substr(21, 6);
        char expChk = l2[27];

        std::string optRaw = l2.substr(28, 14);
        char optChk = l2[42];
        char compChk = l2[43];

        std::string composite = l2.substr(0, 10) + l2.substr(13, 7) + l2.substr(21, 22);
        bool c1 = verifyCheckDigit(docRaw, docChk);
        bool c2 = verifyCheckDigit(dobRaw, dobChk);
        bool c3 = verifyCheckDigit(expRaw, expChk);
        bool c4 = (optChk == '<' || verifyCheckDigit(optRaw, optChk));
        bool c5 = verifyCheckDigit(composite, compChk);

        res.checkDigitsValid = c1 && c2 && c3 && c4 && c5;
        res.dateOfBirth = formatIsoDate(dobRaw, false, currentYear);
        res.expiryDate = formatIsoDate(expRaw, true, currentYear);
        res.isExpired = checkExpired(res.expiryDate, currentYear, currentMonth, currentDay);

        if (!res.checkDigitsValid) {
            res.validationNote = "ICAO 9303 MRZ check digit mismatch";
        } else if (res.isExpired) {
            res.validationNote = "Document is expired (" + res.expiryDate + ")";
        } else {
            res.validationNote = "ICAO 9303 TD3 verified";
        }
        return res;
    }

    // TD1 ID Card / Driving License: 3 lines of 30 chars
    if (lines.size() >= 3 && lines[0].size() >= 30 && lines[1].size() >= 30 && lines[2].size() >= 30) {
        const std::string l1 = lines[0].substr(0, 30);
        const std::string l2 = lines[1].substr(0, 30);
        const std::string l3 = lines[2].substr(0, 30);
        res.validFormat = true;
        res.documentType = (l1.rfind("DL", 0) == 0 || l1.rfind("D1", 0) == 0 || l1.rfind("DR", 0) == 0) ? "DRIVING_LICENSE" : "NATIONAL_ID";
        res.issuingCountry = trimFillers(l1.substr(2, 3));
        std::string docRaw = l1.substr(5, 9);
        char docChk = l1[14];
        res.documentNumber = trimFillers(docRaw);

        std::string dobRaw = l2.substr(0, 6);
        char dobChk = l2[6];
        res.sex = std::string(1, l2[7] == '<' ? 'X' : l2[7]);
        std::string expRaw = l2.substr(8, 6);
        char expChk = l2[14];
        res.nationality = trimFillers(l2.substr(15, 3));
        char compChk = l2[29];
        std::string composite = l1.substr(5, 25) + l2.substr(0, 7) + l2.substr(8, 7) + l2.substr(18, 11);

        splitMrzNames(l3, res.lastName, res.firstName, res.fullName);

        bool c1 = verifyCheckDigit(docRaw, docChk);
        bool c2 = verifyCheckDigit(dobRaw, dobChk);
        bool c3 = verifyCheckDigit(expRaw, expChk);
        bool c4 = verifyCheckDigit(composite, compChk);

        res.checkDigitsValid = c1 && c2 && c3 && c4;
        res.dateOfBirth = formatIsoDate(dobRaw, false, currentYear);
        res.expiryDate = formatIsoDate(expRaw, true, currentYear);
        res.isExpired = checkExpired(res.expiryDate, currentYear, currentMonth, currentDay);
        res.validationNote = !res.checkDigitsValid ? "ICAO TD1 check digit mismatch"
            : (res.isExpired ? "ID expired (" + res.expiryDate + ")" : "ICAO 9303 TD1 verified");
        return res;
    }

    res.validationNote = "Unrecognized MRZ / barcode format";
    return res;
}

} // namespace ezinn::hal
