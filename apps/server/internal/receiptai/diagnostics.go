package receiptai

import (
	"context"
	"errors"
	"fmt"
	"net"

	"github.com/gocql/gocql"
)

type operationFailure struct {
	stage string
	cause error
}

func (e *operationFailure) Error() string { return e.stage + ": " + e.cause.Error() }
func (e *operationFailure) Unwrap() error { return e.cause }

func receiptFailure(stage string, err error) error {
	return &operationFailure{stage: stage, cause: err}
}

// FailureReason logs a fixed stage and error category without identifiers,
// request content, or the underlying driver's message.
func FailureReason(err error) string {
	stage := "receipt_operation"
	var operation *operationFailure
	if errors.As(err, &operation) {
		stage = operation.stage
	}
	var database gocql.RequestError
	var network net.Error
	switch {
	case errors.Is(err, context.Canceled):
		return stage + ":cancelled"
	case errors.Is(err, context.DeadlineExceeded), errors.Is(err, gocql.ErrTimeoutNoResponse), errors.As(err, &network) && network.Timeout():
		return stage + ":timeout"
	case errors.Is(err, gocql.ErrNoConnections), errors.Is(err, gocql.ErrUnavailable):
		return stage + ":db_unavailable"
	case errors.As(err, &database):
		return fmt.Sprintf("%s:cql_%04x", stage, database.Code())
	default:
		return stage + ":failed"
	}
}
