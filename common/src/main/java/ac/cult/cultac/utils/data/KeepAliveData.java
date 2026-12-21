package ac.cult.cultac.utils.data;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;

@RequiredArgsConstructor
@Setter
@Getter
public class KeepAliveData {

    private final long id;
    private final long timeSent;

    private long timeReceived;
    private long transReceived;
}
