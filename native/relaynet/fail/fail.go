package fail

import (
	"context"
	"errors"
	"fmt"
)

type Code int

const (
	Internal              Code = 1
	InvalidArgument       Code = 2
	Cancelled             Code = 3
	Timeout               Code = 4
	CoordinationFailed    Code = 5
	AuthenticationFailed  Code = 6
	ICEFailed             Code = 7
	DirectPathUnavailable Code = 8
	DisallowedPath        Code = 9
	QUICHandshakeFailed   Code = 10
	ProtocolIncompatible  Code = 11
	Closed                Code = 12
	NoPhysicalInterface   Code = 13
)

var names = map[Code]string{
	Internal: "internal", InvalidArgument: "invalid_argument", Cancelled: "cancelled",
	Timeout: "timeout", CoordinationFailed: "coordination_failed",
	AuthenticationFailed: "authentication_failed", ICEFailed: "ice_failed",
	DirectPathUnavailable: "direct_path_unavailable", DisallowedPath: "disallowed_path",
	QUICHandshakeFailed: "quic_handshake_failed", ProtocolIncompatible: "protocol_incompatible",
	Closed: "closed", NoPhysicalInterface: "no_physical_interface",
}

func (c Code) String() string {
	if s, ok := names[c]; ok {
		return s
	}
	return fmt.Sprintf("code_%d", int(c))
}

type Error struct {
	Code Code
	Msg  string
	Err  error
}

func (e *Error) Error() string {
	if e.Err != nil {
		return fmt.Sprintf("%s: %s: %v", e.Code, e.Msg, e.Err)
	}
	return fmt.Sprintf("%s: %s", e.Code, e.Msg)
}

func (e *Error) Unwrap() error { return e.Err }

func New(c Code, msg string) error { return &Error{Code: c, Msg: msg} }

func Wrap(c Code, msg string, err error) error {
	if e, ok := errors.AsType[*Error](err); ok {
		return e
	}
	return &Error{Code: c, Msg: msg, Err: err}
}

func CodeOf(err error) Code {
	if e, ok := errors.AsType[*Error](err); ok {
		return e.Code
	}
	switch {
	case errors.Is(err, context.DeadlineExceeded):
		return Timeout
	case errors.Is(err, context.Canceled):
		return Cancelled
	}
	return Internal
}
