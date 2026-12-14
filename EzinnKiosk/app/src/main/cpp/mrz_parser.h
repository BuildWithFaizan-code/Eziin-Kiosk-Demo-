#ifndef EZINN_MRZ_PARSER_H
#define EZINN_MRZ_PARSER_H

#include <string>

namespace ezinn::hal {

struct ParsedMrzResult {
    bool validFormat = false;
    bool checkDigitsValid = false;
    bool isExpired = false;
    std::string documentType;   // PASSPORT | ID_CARD | DRIVING_LICENSE
    std::string issuingCountry;
    std::string nationality;
    std::string fullName;
    std::string firstName;
    std::string lastName;
    std::string documentNumber;
    std::string dateOfBirth;    // YYYY-MM-DD
    std::string expiryDate;     // YYYY-MM-DD
    std::string sex;
    std::string validationNote;
};

class MrzParser {
public:
    static int computeCheckDigit(const std::string& field);
    static bool verifyCheckDigit(const std::string& field, char expectedDigit);
    static ParsedMrzResult parseAndValidate(const std::string& rawInput, int currentYear, int currentMonth, int currentDay);
};

} // namespace ezinn::hal

#endif
