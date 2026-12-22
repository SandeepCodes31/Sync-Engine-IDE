package com.syncengine.dto.response;

public record CrdtSerializedUpdateResponse(
		long sequence,
		String updateId,
		String updatePayloadBase64) {
}
