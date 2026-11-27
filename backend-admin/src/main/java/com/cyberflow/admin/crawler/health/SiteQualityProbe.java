package com.cyberflow.admin.crawler.health;

import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.LongAdder;

final class SiteQualityProbe {
    SiteQuality.Homepage homepage;

    static HttpResponse.BodyHandler<String> countBytes(LongAdder bytes) {
        var original = HttpResponse.BodyHandlers.ofString();
        return info -> new CountingSubscriber(original.apply(info), bytes);
    }

    private record CountingSubscriber(HttpResponse.BodySubscriber<String> delegate, LongAdder bytes)
            implements HttpResponse.BodySubscriber<String> {
        @Override public CompletionStage<String> getBody() { return delegate.getBody(); }
        @Override public void onSubscribe(Flow.Subscription subscription) { delegate.onSubscribe(subscription); }
        @Override public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) bytes.add(buffer.remaining());
            delegate.onNext(buffers);
        }
        @Override public void onError(Throwable error) { delegate.onError(error); }
        @Override public void onComplete() { delegate.onComplete(); }
    }
}
