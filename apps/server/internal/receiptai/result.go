package receiptai

import (
	"errors"
	"fmt"
	"regexp"
	"slices"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"
)

type DocumentType string

const (
	ItemizedReceipt DocumentType = "itemized_receipt"
	PaymentReceipt  DocumentType = "payment_receipt"
	Invoice         DocumentType = "invoice"
	CardSalesSlip   DocumentType = "card_sales_slip"
	ATMStatement    DocumentType = "atm_statement"
	OtherDocument   DocumentType = "other"
	UnknownDocument DocumentType = "unknown"
)

// DocumentStatus describes extraction only. Transport failures and credit settlement
// belong to the Go job state and cannot be declared by the analyzer.
type DocumentStatus string

const (
	Success    DocumentStatus = "success"
	Partial    DocumentStatus = "partial"
	OutOfScope DocumentStatus = "out_of_scope"
	Unreadable DocumentStatus = "unreadable"
)

type ImageQualityReason string

const (
	QualityBlur  ImageQualityReason = "blur"
	QualityGlare ImageQualityReason = "glare"
)

type Result struct {
	Documents []Document `json:"documents"`
}

type Document struct {
	SourceImageIDs []string            `json:"source_image_ids"`
	Type           DocumentType        `json:"document_type"`
	Status         DocumentStatus      `json:"status"`
	QualityReason  *ImageQualityReason `json:"quality_reason"`
	Merchant       *string             `json:"merchant"`
	Date           *string             `json:"date"`
	Currency       *string             `json:"currency"`
	SubtotalMinor  *int64              `json:"subtotal_minor"`
	DiscountMinor  *int64              `json:"discount_minor"`
	TaxMinor       *int64              `json:"tax_minor"`
	TotalMinor     *int64              `json:"total_minor"`
	Items          []LineItem          `json:"items"`
	Payments       []Payment           `json:"payments"`
	ATMTransfer    *ATMTransfer        `json:"atm_transfer,omitempty"`
}

type ATMTransferDirection string

const (
	ATMWithdrawal ATMTransferDirection = "withdrawal"
	ATMDeposit    ATMTransferDirection = "deposit"
)

type ATMTransfer struct {
	Direction   ATMTransferDirection `json:"direction"`
	AmountMinor int64                `json:"amount_minor"`
	FeeMinor    *int64               `json:"fee_minor"`
}

type LineItem struct {
	Name        *string `json:"name"`
	AmountMinor *int64  `json:"amount_minor"`
}

type Payment struct {
	Method      *string `json:"method"`
	Brand       *string `json:"brand"`
	Issuer      *string `json:"issuer"`
	LastFour    *string `json:"last_four"`
	Label       *string `json:"payment_label"`
	AmountMinor *int64  `json:"amount_minor"`
}

const (
	paymentCreditCard = "credit_card"
	paymentDebitCard  = "debit_card"
)

var paymentMethods = [...]string{paymentCreditCard, paymentDebitCard, "cash", "e_money", "qr", "points", "other"}

type ResultLimits struct {
	MaxJSONBytes   int
	MaxDocuments   int
	MaxItems       int
	MaxPayments    int
	MaxTextRunes   int
	MaxAmountMinor int64
}

// Only static codes belong in provider logs. The wrapped validator error may
// include context that is useful internally but is unnecessary for diagnosis.
type validationError struct {
	code    string
	message string
}

func (e validationError) Error() string { return e.message }

func validationCode(err error) string {
	var validation validationError
	if errors.As(err, &validation) {
		return validation.code
	}
	return "unknown"
}

var lastFour = regexp.MustCompile(`^[0-9]{4}$`)

// DecodeResult checks one analyzer response against its original ordered image group.
// A single image can be used by more than one document.
func DecodeResult(raw []byte, group Group, limits ResultLimits) (Result, error) {
	if limits.MaxJSONBytes <= 0 || limits.MaxDocuments <= 0 || limits.MaxItems <= 0 ||
		limits.MaxPayments <= 0 || limits.MaxTextRunes <= 0 || limits.MaxAmountMinor <= 0 {
		return Result{}, validationError{"invalid_result_limits", "receipt result limits must be positive"}
	}
	imageIDs := make(map[string]bool, len(group.Images))
	for _, image := range group.Images {
		if !identifier.MatchString(image.ID) || imageIDs[image.ID] {
			return Result{}, validationError{"invalid_group_image_id", "invalid or duplicate analyzer group image ID"}
		}
		imageIDs[image.ID] = true
	}
	if len(imageIDs) == 0 {
		return Result{}, validationError{"empty_image_group", "analyzer group must contain an image"}
	}

	var result Result
	if err := decodeStrict(raw, limits.MaxJSONBytes, &result); err != nil {
		return Result{}, fmt.Errorf("receipt result: %w", err)
	}
	if len(result.Documents) == 0 || len(result.Documents) > limits.MaxDocuments {
		return Result{}, validationError{"document_count", "receipt document count is outside the configured limit"}
	}
	for i := range result.Documents {
		document := &result.Documents[i]
		if err := validateDocument(*document, imageIDs, limits); err != nil {
			return Result{}, fmt.Errorf("document %d: %w", i, err)
		}
		if document.Items == nil {
			document.Items = []LineItem{}
		}
		if document.Payments == nil {
			document.Payments = []Payment{}
		}
		if document.ATMTransfer != nil {
			// Workers already running during a rollout use total_minor to identify
			// successful, billable extractions. Publish only the validated principal.
			principal := document.ATMTransfer.AmountMinor
			document.TotalMinor = &principal
			if !safeATMMerchant(document.Merchant) {
				document.Merchant = nil
			}
		}
	}
	return result, nil
}

func validateDocument(document Document, imageIDs map[string]bool, limits ResultLimits) error {
	if len(document.SourceImageIDs) == 0 || len(document.SourceImageIDs) > len(imageIDs) {
		return validationError{"source_image_count", "each document must reference at least one image from the group"}
	}
	seen := make(map[string]bool, len(document.SourceImageIDs))
	for _, id := range document.SourceImageIDs {
		if !imageIDs[id] || seen[id] {
			return validationError{"source_image_id", "document refers to an unknown or repeated source image"}
		}
		seen[id] = true
	}

	switch document.Type {
	case ItemizedReceipt, PaymentReceipt, Invoice, CardSalesSlip, ATMStatement, OtherDocument, UnknownDocument:
	default:
		return validationError{"document_type", "unknown document type"}
	}
	switch document.Status {
	case Success, Partial, OutOfScope, Unreadable:
	default:
		return validationError{"document_status", "unknown document extraction status"}
	}
	if document.QualityReason != nil && (document.Status != Unreadable ||
		(*document.QualityReason != QualityBlur && *document.QualityReason != QualityGlare)) {
		return validationError{"quality_reason", "quality reason must be known blur or glare on an unreadable document"}
	}
	if document.ATMTransfer != nil && document.Type != ATMStatement {
		return validationError{"atm_transfer_type", "ATM transfer details require an ATM statement"}
	}
	if document.Type == OtherDocument && (document.Status == Success || document.Status == Partial) {
		return validationError{"out_of_scope_status", "out-of-scope document type cannot contain a receipt extraction"}
	}
	if document.Status == Success && document.Type != ATMStatement && (document.Type == UnknownDocument || document.TotalMinor == nil) {
		return validationError{"success_fields", "successful extraction requires a known document type and total"}
	}
	if document.Status == OutOfScope || document.Status == Unreadable {
		if document.Merchant != nil || document.Date != nil || document.Currency != nil ||
			document.SubtotalMinor != nil || document.DiscountMinor != nil || document.TaxMinor != nil ||
			document.TotalMinor != nil || len(document.Items) != 0 || len(document.Payments) != 0 || document.ATMTransfer != nil {
			return validationError{"nonextractable_details", "out-of-scope or unreadable documents cannot contain extracted details"}
		}
		return nil
	}

	if !validText(document.Merchant, limits.MaxTextRunes) {
		return validationError{"merchant_text", "invalid merchant text"}
	}
	if document.Date != nil {
		date, err := time.Parse(time.DateOnly, *document.Date)
		if err != nil || date.Year() == 0 {
			return validationError{"purchase_date", "invalid purchase date"}
		}
	}
	if document.Currency != nil && *document.Currency != "JPY" {
		return validationError{"unsupported_currency", "unsupported currency in receipt result"}
	}
	if document.Type == ATMStatement {
		return validateATMTransfer(document, limits.MaxAmountMinor)
	}
	for _, amount := range []*int64{document.SubtotalMinor, document.DiscountMinor, document.TaxMinor, document.TotalMinor} {
		if err := validateAmount(amount, document.Currency, limits.MaxAmountMinor); err != nil {
			return err
		}
	}
	if document.DiscountMinor != nil && *document.DiscountMinor < 0 {
		return validationError{"negative_discount", "discount must be expressed as a non-negative amount"}
	}
	// Printed tax, discounts and subtotal can use different bases. Reconciliation
	// needs explicit evidence about those bases, beyond this extraction contract.

	if len(document.Items) > limits.MaxItems || len(document.Payments) > limits.MaxPayments {
		return validationError{"item_or_payment_count", "item or payment count exceeds the configured limit"}
	}
	for _, item := range document.Items {
		if !validText(item.Name, limits.MaxTextRunes) {
			return validationError{"item_name", "invalid item name"}
		}
		if err := validateAmount(item.AmountMinor, document.Currency, limits.MaxAmountMinor); err != nil {
			return err
		}
	}
	for _, payment := range document.Payments {
		if err := validatePayment(payment, document.Currency, limits); err != nil {
			return err
		}
	}
	return nil
}

func validateATMTransfer(document Document, maxAmount int64) error {
	transfer := document.ATMTransfer
	if transfer == nil {
		return validationError{"atm_transfer_missing", "ATM extraction requires transfer details"}
	}
	if document.Status != Success {
		return validationError{"atm_transfer_status", "ATM transfer details require a successful extraction"}
	}
	if transfer.Direction != ATMWithdrawal && transfer.Direction != ATMDeposit {
		return validationError{"atm_transfer_direction", "unknown ATM transfer direction"}
	}
	if document.SubtotalMinor != nil || document.DiscountMinor != nil || document.TaxMinor != nil ||
		len(document.Items) != 0 || len(document.Payments) != 0 {
		return validationError{"atm_receipt_fields", "ATM transfer must not contain receipt amounts, items or payments"}
	}
	if document.TotalMinor != nil && *document.TotalMinor != transfer.AmountMinor {
		return validationError{"atm_transfer_total", "ATM total can only repeat the transfer principal"}
	}
	if transfer.AmountMinor <= 0 || transfer.FeeMinor != nil && *transfer.FeeMinor < 0 {
		return validationError{"atm_transfer_amount", "ATM transfer amount must be positive and any fee non-negative"}
	}
	if err := validateAmount(&transfer.AmountMinor, document.Currency, maxAmount); err != nil {
		return err
	}
	return validateAmount(transfer.FeeMinor, document.Currency, maxAmount)
}

func safeATMMerchant(name *string) bool {
	if name == nil {
		return true
	}
	// Operator names can include digits (e.g. 7 Bank). Omit labels that resemble
	// account/card numbers or balance lines even though the schema has no such fields.
	digits := 0
	for _, char := range *name {
		if unicode.Is(unicode.Sc, char) || char == '*' || char == '＊' {
			return false
		}
		if unicode.IsDigit(char) {
			digits++
		}
	}
	label := strings.ToLower(*name)
	return digits < 4 && !strings.Contains(label, "残高") && !strings.Contains(label, "balance") &&
		!strings.Contains(label, "口座番号") && !strings.Contains(label, "account number")
}

func validatePayment(payment Payment, currency *string, limits ResultLimits) error {
	var card bool
	if payment.Method != nil {
		if !slices.Contains(paymentMethods[:], *payment.Method) {
			return validationError{"payment_method", "unknown payment method"}
		}
		card = *payment.Method == paymentCreditCard || *payment.Method == paymentDebitCard
	}
	if payment.LastFour != nil && (!card || !lastFour.MatchString(*payment.LastFour)) {
		return validationError{"card_last_four", "last_four must be four ASCII digits from a card payment"}
	}
	for _, text := range []*string{payment.Brand, payment.Issuer, payment.Label} {
		if !validText(text, limits.MaxTextRunes) {
			return validationError{"payment_text", "invalid payment text"}
		}
	}
	return validateAmount(payment.AmountMinor, currency, limits.MaxAmountMinor)
}

func validateAmount(amount *int64, currency *string, max int64) error {
	if amount == nil {
		return nil
	}
	if currency == nil {
		return validationError{"missing_currency", "extracted amounts require a currency"}
	}
	if *amount < -max || *amount > max {
		return validationError{"amount_range", "amount exceeds the configured minor-unit range"}
	}
	return nil
}

func validText(text *string, maxRunes int) bool {
	return text == nil || (strings.TrimSpace(*text) != "" && utf8.RuneCountInString(*text) <= maxRunes &&
		strings.IndexFunc(*text, unicode.IsControl) == -1)
}
