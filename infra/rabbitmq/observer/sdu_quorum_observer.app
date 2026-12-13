{application, sdu_quorum_observer,
 [{description, "Read-only Analytics quorum depth"},
  {vsn, "1.0.0"},
  {modules, [sdu_quorum_observer]},
  {registered, []},
  {applications, [kernel, stdlib, crypto, rabbit, rabbitmq_management]}]}.
