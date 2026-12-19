package local.n3duo.receiver;

/** WebRTC counters are cumulative. Silence may still produce Opus packets
 * and faint decoder noise. Judge each fresh interval, not the lifetime sum. */
public final class RtcSound {
    private long previousPackets;
    private double previousEnergy,previousDuration;
    private long lastSignal=-1;

    public void observe(long now,long packets,double energy,double duration,double level){
        if(packets<previousPackets || duration<previousDuration || energy<previousEnergy){
            previousPackets=0;previousEnergy=0;previousDuration=0;lastSignal=-1;
        }
        double seconds=duration-previousDuration;
        double delta=energy-previousEnergy;
        // Limit the integration period so that a short chime still registers
        // when a slow receiver collects two reports together.
        double span=seconds>0?Math.min(2,Math.max(.02,seconds)):1;
        if(packets>previousPackets && (level>=.004 || delta>=span*.00000225))lastSignal=now;
        previousPackets=packets;previousEnergy=energy;previousDuration=duration;
    }
    public boolean current(long now){return lastSignal>=0 && now-lastSignal<4000;}
    public boolean recent(long now){return lastSignal>=0 && now-lastSignal<30000;}
}
