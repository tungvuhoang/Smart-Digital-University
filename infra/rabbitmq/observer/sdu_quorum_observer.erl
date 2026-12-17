-module(sdu_quorum_observer).
-behaviour(rabbit_mgmt_extension).
-export([dispatcher/0, web_ui/0, init/2, allowed_methods/2, is_authorized/2,
         content_types_provided/2, measure/2, depths/1]).

-define(VHOST, <<"sdu">>).
-define(QUEUE, <<"sdu.analytics.events.v1">>).
-define(TIMEOUT_MS, 1500).

dispatcher() -> [{"/sdu/analytics/quorum-depth", ?MODULE, []}].
web_ui() -> [].

init(Req, _) ->
    {cowboy_rest, cowboy_req:set_resp_header(<<"cache-control">>, <<"no-store">>, Req), undefined}.

allowed_methods(Req, Ctx) -> {[<<"GET">>], Req, Ctx}.
content_types_provided(Req, Ctx) -> {[{<<"application/json">>, measure}], Req, Ctx}.

%% This credential has no RabbitMQ user, vhost permissions or management tag.
is_authorized(Req, Ctx) ->
    Deny = {{false, <<"Basic realm=\"Analytics quorum observer\"">>}, Req, Ctx},
    try
        {basic, <<"sdu_quorum_observer">>, Password} = cowboy_req:parse_header(<<"authorization">>, Req),
        {ok, Raw} = file:read_file("/run/secrets/sdu-rabbit/quorum-observer"),
        Secret = string:trim(Raw, trailing, "\r\n"),
        true = byte_size(Secret) > 0,
        true = crypto:hash_equals(crypto:hash(sha256, Secret), crypto:hash(sha256, Password)),
        {true, Req, Ctx}
    catch _:_ -> Deny end.

measure(Req, Ctx) ->
    Nonce = cowboy_req:header(<<"x-sdu-observation-id">>, Req, <<>>),
    case {cowboy_req:qs(Req), re:run(Nonce, <<"^[a-f0-9]{32}$">>, [{capture, none}])} of
        {<<>>, match} -> read_quorum(Req, Ctx, Nonce);
        _ -> {stop, cowboy_req:reply(400, Req), Ctx}
    end.

read_quorum(Req, Ctx, Nonce) ->
    Started = erlang:monotonic_time(millisecond),
    Resource = rabbit_misc:r(?VHOST, queue, ?QUEUE),
    try
        {ok, Queue} = rabbit_amqqueue:lookup(Resource),
        rabbit_quorum_queue = amqqueue:get_type(Queue),
        {Name, _} = Server = amqqueue:get_pid(Queue),
        {ok, {Resource, Ready, Unacked}, {Name, _}} =
            ra:consistent_query(Server, {?MODULE, depths, []}, ?TIMEOUT_MS),
        true = erlang:monotonic_time(millisecond) - Started < ?TIMEOUT_MS,
        Body = rabbit_json:encode(#{vhost => ?VHOST, queue => ?QUEUE, ready => Ready,
                                    unacked => Unacked, observationId => Nonce}),
        {Body, Req, Ctx}
    catch _:_ -> {stop, cowboy_req:reply(503, Req), Ctx} end.

depths(State) ->
    %% Keep a machine-version mismatch from raising in the Ra leader process.
    try
        #{config := #{resource := Resource}} = rabbit_fifo:overview(State),
        Ready = rabbit_fifo:query_messages_ready(State),
        Unacked = rabbit_fifo:query_messages_checked_out(State),
        true = is_integer(Ready) andalso Ready >= 0 andalso is_integer(Unacked) andalso Unacked >= 0,
        %% Messages retained for at-least-once dead lettering can survive both counts.
        true = Ready + Unacked =:= rabbit_fifo:query_messages_total(State),
        {Resource, Ready, Unacked}
    catch _:_ -> unknown end.
